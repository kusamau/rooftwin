"""Publishes recorded (or synthetic) telemetry on the same topics as the bridge."""

from __future__ import annotations

import json
import logging
import os
import signal
import threading
from datetime import datetime, timezone
from pathlib import Path

from . import contract, mqtt, store, synthetic

log = logging.getLogger("replay")

MAX_GAP_S = 10.0  # do not sleep through the night between two recordings


def load_rows(directory: Path, extra_milliohm: float = 0.0) -> list[dict]:
    files = sorted(directory.glob("*.parquet"))
    if files:
        log.info("replaying %d file(s) from %s", len(files), directory)
        return store.read(files)
    log.info("no Parquet in %s: generating one synthetic hour", directory)
    serials = {
        "mppt": os.environ.get("MPPT_SERIAL", "HQ223242XYT"),
        "shunt": os.environ.get("SHUNT_SERIAL", "HQ2435GMKJX"),
    }
    return list(
        synthetic.rows(
            datetime.now(timezone.utc),
            3600,
            serials,
            site=os.environ.get("SITE", "home"),
            extra_milliohm=extra_milliohm,
        )
    )


def restamp(payload: str, now: datetime) -> bytes:
    """The twin sees replayed data as current; the 'source' user property says what it is."""
    body = json.loads(payload)
    body["observedAt"] = contract.utc_iso(now)
    return contract.encode(body)


def main() -> None:
    directory = Path(os.environ.get("REPLAY_DIR", "/data/replay"))
    speed = float(os.environ.get("REPLAY_SPEED", "1"))
    if speed <= 0:
        raise SystemExit("REPLAY_SPEED must be > 0")
    # Not retained by default: replayed values must not linger in the broker and pose as the
    # last known state once the live bridge takes over.
    retain = os.environ.get("REPLAY_RETAIN", "false").lower() == "true"
    site = os.environ.get("SITE", "home")
    rows = load_rows(directory, float(os.environ.get("FAULT_EXTRA_MILLIOHM", "0")))

    stop = threading.Event()
    signal.signal(signal.SIGTERM, lambda *_: stop.set())
    signal.signal(signal.SIGINT, lambda *_: stop.set())
    client = mqtt.connect("rooftwin-replay", site, "replay")
    sequences: dict[str, int] = {}
    while not stop.is_set():
        previous = None
        for row in rows:
            if previous is not None:
                gap = min((row["ts"] - previous).total_seconds(), MAX_GAP_S)
                if stop.wait(max(gap, 0.0) / speed):
                    break
            previous = row["ts"]
            while not client.is_connected():
                if stop.wait(0.2):
                    break
            if stop.is_set():
                break
            serial = row["serial"]
            sequences[serial] = sequences.get(serial, 0) + 1
            mqtt.publish_telemetry(
                client,
                row["topic"],
                restamp(row["payload"], datetime.now(timezone.utc)),
                serial=serial,
                seq=sequences[serial],
                source="replay",
                retain=retain,
            )
        stop.wait(1.0 / speed)
    mqtt.shutdown(client, site, "replay")


if __name__ == "__main__":
    logging.basicConfig(level=os.environ.get("LOG_LEVEL", "INFO"), format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    main()

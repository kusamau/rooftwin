"""Subscribes to solar/# and appends telemetry to Parquet, so that you grow your own replay set."""

from __future__ import annotations

import logging
import os
import queue
import signal
import threading
import time
from datetime import date, datetime, timezone
from pathlib import Path
from typing import Optional

from . import mqtt, store

log = logging.getLogger("recorder")


def to_row(topic: str, payload: bytes, user_properties, received: datetime) -> Optional[dict]:
    """Turns a message into a row, or None if it should not be recorded."""
    if not topic.endswith("/telemetry"):
        return None
    meta = dict(user_properties or [])
    source = meta.get("source", "unknown")
    if source != "live":
        return None  # never re-record replayed or synthetic data as if it had happened
    try:
        text = payload.decode("utf-8")
        seq = int(meta["seq"])
        serial = meta["serial"]
    except (UnicodeDecodeError, KeyError, ValueError):
        return None
    return {"ts": received, "topic": topic, "serial": serial, "seq": seq, "source": source, "payload": text}


class Recorder:
    def __init__(self, root: Path):
        self.root = root
        self.buffer: list[dict] = []
        self._parts = 0

    def add(self, row: dict) -> None:
        self.buffer.append(row)

    def flush(self) -> None:
        by_day: dict[date, list[dict]] = {}
        for row in self.buffer:
            by_day.setdefault(row["ts"].date(), []).append(row)
        for day, rows in by_day.items():
            self._parts += 1
            name = f"part-{int(time.time() * 1000)}-{self._parts}.parquet"
            store.write(self.root / day.isoformat() / name, rows)
        self.buffer.clear()

    def compact_before(self, today: date) -> None:
        for folder in sorted(p for p in self.root.glob("????-??-??") if p.is_dir()):
            day = date.fromisoformat(folder.name)
            if day < today:
                target = store.compact(self.root, day)
                if target:
                    log.info("compacted %s", target)


def main() -> None:
    root = Path(os.environ.get("RECORD_DIR", "/data/recorded"))
    flush_every = float(os.environ.get("FLUSH_SECONDS", "60"))
    messages: queue.Queue[dict] = queue.Queue(maxsize=100_000)
    stop = threading.Event()
    signal.signal(signal.SIGTERM, lambda *_: stop.set())
    signal.signal(signal.SIGINT, lambda *_: stop.set())

    def on_message(_client, _userdata, message):
        # A retained message is an old reading that the broker replays on subscribe: skip it.
        if message.retain:
            return
        props = getattr(message.properties, "UserProperty", None)
        row = to_row(message.topic, message.payload, props, datetime.now(timezone.utc))
        if row:
            try:
                messages.put_nowait(row)
            except queue.Full:
                log.warning("queue full, dropping")

    client = mqtt.connect("rooftwin-recorder", on_connected=lambda c: c.subscribe("solar/#", qos=1))
    client.on_message = on_message
    recorder = Recorder(root)
    recorder.compact_before(datetime.now(timezone.utc).date())
    next_flush = time.monotonic() + flush_every
    while not stop.is_set():
        try:
            recorder.add(messages.get(timeout=0.5))
        except queue.Empty:
            pass
        if time.monotonic() >= next_flush:
            recorder.flush()
            recorder.compact_before(datetime.now(timezone.utc).date())
            next_flush = time.monotonic() + flush_every
    while not messages.empty():
        recorder.add(messages.get_nowait())
    recorder.flush()
    mqtt.shutdown(client)


if __name__ == "__main__":
    logging.basicConfig(level=os.environ.get("LOG_LEVEL", "INFO"), format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    main()

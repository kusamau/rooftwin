"""BLE-to-MQTT bridge: listens for Victron advertisements, publishes telemetry. Read-only on BLE."""

from __future__ import annotations

import asyncio
import json
import logging
import os
import signal
import time
from datetime import datetime, timezone
from pathlib import Path
from typing import Callable

from victron_ble.exceptions import AdvertisementKeyMismatchError

from . import contract, mqtt
from .config import BridgeConfig, load
from .decode import decode

log = logging.getLogger("bridge")

VICTRON_COMPANY_ID = 0x02E1
HEARTBEAT = Path(os.environ.get("HEARTBEAT_FILE", "/tmp/heartbeat.json"))


class Bridge:
    """Everything except the radio, so that it can be tested without one."""

    def __init__(
        self,
        config: BridgeConfig,
        publish: Callable[..., object],
        monotonic: Callable[[], float] = time.monotonic,
        now: Callable[[], datetime] = lambda: datetime.now(timezone.utc),
        heartbeat: Path = HEARTBEAT,
    ):
        self.config = config
        self._publish = publish
        self._monotonic = monotonic
        self._now = now
        self._heartbeat = heartbeat
        self._last_published: dict[str, float] = {}
        self._last_seen_wall: dict[str, float] = {}
        self._seq: dict[str, int] = {}
        self._last_warning: dict[str, float] = {}

    def on_advertisement(self, mac: str, data: bytes) -> bool:
        """Handles the Victron manufacturer data of one advertisement. True if published."""
        device = self.config.devices.get(mac.upper())
        if device is None or not data or data[0] != 0x10:
            return False
        now = self._monotonic()
        last = self._last_published.get(device.serial)
        # A little slack, so advertisements arriving every ~1 s are not halved by jitter.
        if last is not None and now - last < self.config.min_interval_s * 0.9:
            return False
        try:
            readings = decode(device.kind, device.key, data)
        except AdvertisementKeyMismatchError:
            self._warn(device.serial, "wrong advertisement key (re-read it in VictronConnect)")
            return False
        except ValueError as error:
            self._warn(device.serial, str(error))
            return False

        seq = self._seq.get(device.serial, 0) + 1
        self._seq[device.serial] = seq
        body = contract.envelope(device.kind, self._now(), readings)
        self._publish(
            contract.telemetry_topic(self.config.site, device.kind, device.serial),
            contract.encode(body),
            serial=device.serial,
            seq=seq,
            source="live",
            retain=True,
        )
        self._last_published[device.serial] = now
        self._last_seen_wall[device.serial] = time.time()
        self._write_heartbeat()
        return True

    def _warn(self, serial: str, message: str) -> None:
        now = self._monotonic()
        if now - self._last_warning.get(serial, float("-inf")) >= 60:
            self._last_warning[serial] = now
            log.warning("%s: %s", serial, message)

    def _write_heartbeat(self) -> None:
        state = {d.serial: self._last_seen_wall.get(d.serial, 0) for d in self.config.devices.values()}
        temp = self._heartbeat.with_suffix(".tmp")
        temp.write_text(json.dumps(state), encoding="utf-8")
        temp.replace(self._heartbeat)


async def _scan(bridge: Bridge, stop: asyncio.Event) -> None:
    from bleak import BleakScanner  # imported here: tests need no Bluetooth stack

    def callback(device, advertisement):
        data = advertisement.manufacturer_data.get(VICTRON_COMPANY_ID)
        if data:
            bridge.on_advertisement(device.address, data)

    async with BleakScanner(detection_callback=callback):
        log.info("scanning for %d device(s)", len(bridge.config.devices))
        await stop.wait()


async def _main() -> None:
    config = load(os.environ.get("BRIDGE_CONFIG", "/etc/rooftwin/bridge.yaml"))
    client = mqtt.connect("rooftwin-bridge", config.site, "bridge")

    def publish(topic, payload, **meta):
        # While disconnected, drop. A queue of stale readings replayed later is worse than a gap,
        # and the sequence number makes the gap visible.
        if client.is_connected():
            mqtt.publish_telemetry(client, topic, payload, **meta)

    stop = asyncio.Event()
    loop = asyncio.get_running_loop()
    for sig in (signal.SIGINT, signal.SIGTERM):
        loop.add_signal_handler(sig, stop.set)
    try:
        await _scan(Bridge(config, publish), stop)
    finally:
        mqtt.shutdown(client, config.site, "bridge")


if __name__ == "__main__":
    logging.basicConfig(level=os.environ.get("LOG_LEVEL", "INFO"), format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    asyncio.run(_main())

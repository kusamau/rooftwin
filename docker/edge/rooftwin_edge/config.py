"""Bridge configuration. The file holds encryption keys: keep it out of Git."""

from __future__ import annotations

import re
from dataclasses import dataclass, field

import yaml

_MAC = re.compile(r"^[0-9A-F]{2}(:[0-9A-F]{2}){5}$")
_KEY = re.compile(r"^[0-9a-fA-F]{32}$")
_NAME = re.compile(r"^[A-Za-z0-9_-]+$")


@dataclass(frozen=True)
class Device:
    serial: str
    kind: str
    mac: str
    key: str = field(repr=False)  # never ends up in a log line by accident


@dataclass(frozen=True)
class BridgeConfig:
    site: str
    devices: dict[str, Device]  # by MAC address
    min_interval_s: float = 1.0


def load(path: str) -> BridgeConfig:
    with open(path, encoding="utf-8") as handle:
        return parse(yaml.safe_load(handle))


def parse(raw: dict) -> BridgeConfig:
    site = str(raw.get("site", "home"))
    if not _NAME.match(site):
        raise ValueError("site must be a single topic level (letters, digits, - and _)")
    devices = {}
    for entry in raw.get("devices") or []:
        serial, kind = str(entry["serial"]), str(entry["kind"])
        mac, key = str(entry["mac"]).upper(), str(entry["key"])
        if not _NAME.match(serial):
            raise ValueError(f"invalid serial {serial!r}")
        if kind not in ("mppt", "shunt"):
            raise ValueError(f"{serial}: kind must be 'mppt' or 'shunt'")
        if not _MAC.match(mac):
            raise ValueError(f"{serial}: mac must look like AA:BB:CC:DD:EE:FF")
        if not _KEY.match(key):
            # Deliberately does not echo the value.
            raise ValueError(f"{serial}: key must be 32 hexadecimal characters")
        devices[mac] = Device(serial, kind, mac, key)
    if not devices:
        raise ValueError("no devices configured")
    return BridgeConfig(site, devices, float(raw.get("minIntervalSeconds", 1.0)))

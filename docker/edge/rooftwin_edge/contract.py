"""The wire contract every publisher shares: topics, DTMIs and MQTT 5 metadata.

The payload is exactly the JSON that Java's TwinJson accepts. Transport metadata (device serial,
sequence number, data source) travels as MQTT 5 user properties, so it never has to be added to
the information model.
"""

from __future__ import annotations

import json
from datetime import datetime, timezone

DTMI_PREFIX = "dtmi:io:github:kusamau:rooftwin:"
MODELS = {
    "mppt": DTMI_PREFIX + "MpptChargeController;1",
    "shunt": DTMI_PREFIX + "SmartShunt;1",
}
TWIN_IDS = {"mppt": "mppt-1", "shunt": "shunt-1"}


def telemetry_topic(site: str, kind: str, serial: str) -> str:
    return f"solar/{site}/{kind}/{serial}/telemetry"


def status_topic(site: str, publisher: str) -> str:
    return f"solar/{site}/gateway/{publisher}/status"


def utc_iso(when: datetime) -> str:
    return when.astimezone(timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")


def envelope(kind: str, observed_at: datetime, readings: dict) -> dict:
    """Builds a payload. Optional readings that are None are left out, never sent as null."""
    body = {"$model": MODELS[kind], "twinId": TWIN_IDS[kind], "observedAt": utc_iso(observed_at)}
    body.update({k: v for k, v in readings.items() if v is not None})
    return body


def encode(body: dict) -> bytes:
    return json.dumps(body, separators=(",", ":"), allow_nan=False).encode("utf-8")

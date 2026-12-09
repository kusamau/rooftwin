"""Victron Instant Readout advertisement -> rooftwin telemetry readings. No I/O in here."""

from __future__ import annotations

from typing import Optional

from victron_ble.devices.battery_monitor import BatteryMonitor
from victron_ble.devices.solar_charger import SolarCharger

PARSERS = {"mppt": SolarCharger, "shunt": BatteryMonitor}

# Byte 0 of an Instant Readout record is 0x10; byte 4 says which kind of record follows.
RECORD_TYPES = {"mppt": 0x01, "shunt": 0x02}


class Unusable(ValueError):
    """The advertisement decoded, but lacks a reading the model requires."""


def decode(kind: str, key: str, raw: bytes) -> dict:
    """Decrypts and decodes one advertisement.

    Raises AdvertisementKeyMismatchError for a wrong key, Unusable when a required reading is
    missing, and ValueError for anything else the decoder cannot interpret.

    Note: Instant Readout is encrypted (AES-CTR) but carries no message authentication code.
    A successful decode is not proof of who sent the advertisement.
    """
    if len(raw) < 9 or raw[0] != 0x10 or raw[4] != RECORD_TYPES[kind]:
        raise ValueError(f"not an Instant Readout record for kind {kind!r}")
    parser = PARSERS[kind](key)
    plain = parser.decrypt(raw)
    return _shunt(parser, plain) if kind == "shunt" else _mppt(parser, plain)


def _shunt(parser: BatteryMonitor, plain: bytes) -> dict:
    # The alarm field is a bit mask, but victron-ble 0.9.4 reads it into a plain Enum, which
    # raises on two simultaneous alarms (e.g. low voltage + low SoC = 5): exactly when the data
    # matters most. Keep the raw mask and hide it from the library.
    alarm_flags = int.from_bytes(plain[4:6], "little")
    values = parser.parse_decrypted(plain[:4] + b"\x00\x00" + plain[6:])
    return {
        "voltageV": _required(values, "voltage"),
        "currentA": _required(values, "current"),
        # Unknown until the SmartShunt has been synchronised by a full charge.
        "socPct": values["soc"],
        "consumedAh": values["consumed_ah"],
        # Absent while charging.
        "timeToGoMin": _optional_float(values["remaining_mins"]),
        "alarmFlags": alarm_flags,
    }


def _mppt(parser: SolarCharger, plain: bytes) -> dict:
    # Keep the raw codes for the same reason: a new firmware code must not drop the snapshot.
    state, error = plain[0], plain[1]
    if state == 0xFF or error == 0xFF:
        raise Unusable("charge state or charger error not available")
    values = parser.parse_decrypted(b"\x00\x00" + plain[2:])
    return {
        "pvPowerW": float(_required(values, "solar_power")),
        "batteryVoltageV": _required(values, "battery_voltage"),
        "batteryCurrentA": _required(values, "battery_charging_current"),
        "chargeStateCode": state,
        "chargerErrorCode": error,
        "dailyEnergyKwh": _required(values, "yield_today") / 1000.0,
    }


def _required(values: dict, name: str):
    value = values[name]
    if value is None:
        raise Unusable(f"{name} not available")
    return value


def _optional_float(value) -> Optional[float]:
    return None if value is None else float(value)

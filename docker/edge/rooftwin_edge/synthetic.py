"""A small synthetic day: enough physics to exercise the pipeline, not a model of the system.

The two voltage readings differ by I x R of the wiring between the two measuring points, which is
what the twin's bus-voltage check looks at. `extra_milliohm` simulates a corroding lug.
"""

from __future__ import annotations

import math
from datetime import datetime, timedelta
from typing import Iterator

from . import contract

PATH_MILLIOHM = 8.0


def sample(second: int, extra_milliohm: float = 0.0) -> dict[str, dict]:
    """Readings of both devices at a given second of the synthetic day."""
    hour = (second % 86400) / 3600.0
    sun = max(0.0, math.sin(math.pi * (hour - 8.0) / 8.0)) if 8.0 <= hour <= 16.0 else 0.0
    pv_w = round(420.0 * sun)
    inverter_a = 26.0 if (second % 900) < 60 else 0.0  # one minute of inverter every 15 minutes
    charge_a = round(pv_w * 0.96 / 13.2, 1)
    bank_a = round(charge_a - inverter_a - 0.15, 3)
    shunt_v = 12.6 + 0.6 * sun + 0.012 * bank_a
    mppt_v = shunt_v + charge_a * (PATH_MILLIOHM + extra_milliohm) / 1000.0
    soc = round(min(100.0, max(0.0, 78.0 + 18.0 * sun - 0.2 * (inverter_a > 0))), 1)
    return {
        "mppt": {
            "pvPowerW": float(pv_w),
            "batteryVoltageV": round(mppt_v, 2),
            "batteryCurrentA": charge_a,
            "chargeStateCode": 3 if pv_w > 0 else 0,
            "chargerErrorCode": 0,
            "dailyEnergyKwh": round(420.0 * _sun_hours(hour) / 1000.0, 2),
        },
        "shunt": {
            "voltageV": round(shunt_v, 2),
            "currentA": bank_a,
            "socPct": soc,
            "consumedAh": round(-(100.0 - soc) * 2.59, 1),
            "timeToGoMin": None if bank_a >= 0 else round(soc * 2.59 / -bank_a * 60.0),
            "alarmFlags": 0,
        },
    }


def _sun_hours(hour: float) -> float:
    """Integral of the half-sine from 08:00 to `hour`, in full-power hours."""
    t = min(max(hour - 8.0, 0.0), 8.0)
    return (8.0 / math.pi) * (1.0 - math.cos(math.pi * t / 8.0))


def rows(
    start: datetime,
    seconds: int,
    serials: dict[str, str],
    site: str = "home",
    start_second: int = 11 * 3600,
    extra_milliohm: float = 0.0,
) -> Iterator[dict]:
    """Rows in the recorder's schema, one per device per second."""
    for i in range(seconds):
        when = start + timedelta(seconds=i)
        for kind, readings in sample(start_second + i, extra_milliohm).items():
            body = contract.envelope(kind, when, readings)
            yield {
                "ts": when,
                "topic": contract.telemetry_topic(site, kind, serials[kind]),
                "serial": serials[kind],
                "seq": i + 1,
                "source": "synthetic",
                "payload": contract.encode(body).decode("utf-8"),
            }

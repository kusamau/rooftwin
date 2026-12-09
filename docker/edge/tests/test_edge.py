"""No radio, no broker. Advertisement vectors come from victron-ble's own tests (Unlicense)."""

import json
import re
from datetime import datetime, timezone
from pathlib import Path

import pytest
from victron_ble.devices.battery_monitor import BatteryMonitor
from victron_ble.devices.solar_charger import SolarCharger

from rooftwin_edge import config, contract, decode, recorder, replay, store, synthetic
from rooftwin_edge.bridge import Bridge

MPPT_KEY, MPPT_ADV = "adeccb947395801a4dd45a2eaa44bf17", "100242a0016207adceb37b605d7e0ee21b24df5c"
SHUNT_KEY, SHUNT_ADV = "aff4d0995b7d1e176c0c33ecb9e70dcd", "100289a302b040af925d09a4d89aa0128bdef48c6298a9"
SERIALS = {"mppt": "HQ223242XYT", "shunt": "HQ2435GMKJX"}
ROOT = Path(__file__).resolve().parents[3]
NOW = datetime(2026, 12, 9, 12, 0, tzinfo=timezone.utc)


def bridge_config():
    return config.parse(
        {
            "site": "home",
            "devices": [
                {"serial": SERIALS["mppt"], "kind": "mppt", "mac": "aa:bb:cc:00:00:01", "key": MPPT_KEY},
                {"serial": SERIALS["shunt"], "kind": "shunt", "mac": "AA:BB:CC:00:00:02", "key": SHUNT_KEY},
            ],
        }
    )


def test_decodes_solar_charger():
    readings = decode.decode("mppt", MPPT_KEY, bytes.fromhex(MPPT_ADV))
    assert readings == {
        "pvPowerW": 19.0,
        "batteryVoltageV": 13.88,
        "batteryCurrentA": 1.4,
        "chargeStateCode": 4,
        "chargerErrorCode": 0,
        "dailyEnergyKwh": 0.03,
    }


def test_decodes_smart_shunt_and_leaves_time_to_go_absent():
    readings = decode.decode("shunt", SHUNT_KEY, bytes.fromhex(SHUNT_ADV))
    body = contract.envelope("shunt", NOW, readings)
    assert body["voltageV"] == 12.53 and body["socPct"] == 50.0 and body["consumedAh"] == -50.0
    assert "timeToGoMin" not in body


def test_two_simultaneous_alarms_survive():
    plain = bytearray(BatteryMonitor(SHUNT_KEY).decrypt(bytes.fromhex(SHUNT_ADV)))
    plain[4:6] = (5).to_bytes(2, "little")
    with pytest.raises(ValueError):  # the upstream behaviour we work around
        BatteryMonitor(SHUNT_KEY).parse_decrypted(bytes(plain))
    assert decode._shunt(BatteryMonitor(SHUNT_KEY), bytes(plain))["alarmFlags"] == 5


def test_unknown_charge_state_is_passed_through():
    plain = bytearray(SolarCharger(MPPT_KEY).decrypt(bytes.fromhex(MPPT_ADV)))
    plain[0] = 99
    assert decode._mppt(SolarCharger(MPPT_KEY), bytes(plain))["chargeStateCode"] == 99


def test_kind_mismatch_is_rejected():
    with pytest.raises(ValueError):
        decode.decode("shunt", MPPT_KEY, bytes.fromhex(MPPT_ADV))


def test_bridge_publishes_throttles_and_counts(tmp_path):
    sent, clock = [], [100.0]
    bridge = Bridge(
        bridge_config(),
        lambda topic, payload, **meta: sent.append((topic, json.loads(payload), meta)),
        monotonic=lambda: clock[0],
        now=lambda: NOW,
        heartbeat=tmp_path / "hb.json",
    )
    advert = bytes.fromhex(MPPT_ADV)
    assert bridge.on_advertisement("AA:BB:CC:00:00:01", advert)
    assert not bridge.on_advertisement("AA:BB:CC:00:00:01", advert)  # within 1 s
    clock[0] += 1.0
    assert bridge.on_advertisement("aa:bb:cc:00:00:01", advert)
    assert not bridge.on_advertisement("11:22:33:44:55:66", advert)  # not ours

    topic, body, meta = sent[-1]
    assert topic == "solar/home/mppt/HQ223242XYT/telemetry"
    assert body["twinId"] == "mppt-1" and body["observedAt"] == "2026-12-09T12:00:00.000Z"
    assert meta == {"serial": "HQ223242XYT", "seq": 2, "source": "live", "retain": True}
    beat = json.loads((tmp_path / "hb.json").read_text())
    assert beat["HQ223242XYT"] > 0 and beat["HQ2435GMKJX"] == 0  # one silent device


def test_wrong_key_publishes_nothing(tmp_path):
    cfg = config.parse(
        {"devices": [{"serial": "X1", "kind": "mppt", "mac": "AA:BB:CC:00:00:01", "key": "f" * 32}]}
    )
    sent = []
    bridge = Bridge(cfg, lambda *a, **k: sent.append(a), heartbeat=tmp_path / "hb.json")
    assert not bridge.on_advertisement("AA:BB:CC:00:00:01", bytes.fromhex(MPPT_ADV))
    assert sent == []


def test_config_never_echoes_keys():
    cfg = bridge_config()
    assert MPPT_KEY not in repr(cfg)
    with pytest.raises(ValueError) as error:
        config.parse({"devices": [{"serial": "X", "kind": "mppt", "mac": "AA:BB:CC:00:00:01", "key": "s3cret"}]})
    assert "s3cret" not in str(error.value)


def test_publishers_use_only_fields_the_dtdl_declares():
    names = {}
    for kind, file in (("mppt", "MpptChargeController"), ("shunt", "SmartShunt")):
        model = json.loads((ROOT / "models" / "dtdl" / f"{file}.json").read_text())
        assert model["@id"] == contract.MODELS[kind]
        names[kind] = {
            c["name"] for c in model["contents"] if "Telemetry" in ([c["@type"]] if isinstance(c["@type"], str) else c["@type"])
        }
    for second in (0, 11 * 3600, 11 * 3600 + 10):
        for kind, readings in synthetic.sample(second).items():
            assert set(readings) <= names[kind]


def test_synthetic_fault_widens_the_voltage_delta():
    def delta(extra):
        s = synthetic.sample(12 * 3600 + 120, extra)
        return s["mppt"]["batteryVoltageV"] - s["shunt"]["voltageV"]

    assert delta(0) < 0.35 < delta(20)


def test_recorder_keeps_only_live_telemetry():
    props = [("serial", "X1"), ("seq", "7"), ("source", "live")]
    assert recorder.to_row("solar/home/mppt/X1/telemetry", b"{}", props, NOW)["seq"] == 7
    assert recorder.to_row("solar/home/gateway/bridge/status", b"online", props, NOW) is None
    replayed = [("serial", "X1"), ("seq", "7"), ("source", "replay")]
    assert recorder.to_row("solar/home/mppt/X1/telemetry", b"{}", replayed, NOW) is None
    assert recorder.to_row("solar/home/mppt/X1/telemetry", b"{}", None, NOW) is None


def test_record_compact_replay_round_trip(tmp_path):
    rows = list(synthetic.rows(NOW, 3, SERIALS))
    rec = recorder.Recorder(tmp_path)
    for row in rows[:4]:
        rec.add(row)
    rec.flush()
    for row in rows[4:]:
        rec.add(row)
    rec.flush()
    rec.compact_before(datetime(2026, 12, 10).date())
    daily = tmp_path / "2026-12-09.parquet"
    assert daily.exists() and not (tmp_path / "2026-12-09").exists()
    back = replay.load_rows(tmp_path)
    assert len(back) == 6 and {r["payload"] for r in back} == {r["payload"] for r in rows}
    assert json.loads(replay.restamp(back[0]["payload"], NOW))["observedAt"] == "2026-12-09T12:00:00.000Z"

"""A thin MQTT 5 client wrapper shared by the bridge, the replay simulator and the recorder."""

from __future__ import annotations

import logging
import os
from typing import Callable, Optional

import paho.mqtt.client as paho
from paho.mqtt.packettypes import PacketTypes
from paho.mqtt.properties import Properties

from .contract import status_topic

log = logging.getLogger(__name__)


def connect(
    client_id: str,
    site: Optional[str] = None,
    publisher: Optional[str] = None,
    on_connected: Optional[Callable[[paho.Client], None]] = None,
) -> paho.Client:
    """Connects in the background and keeps reconnecting.

    With a site and publisher name, the client registers a retained last will: if it dies without
    saying goodbye, the broker publishes "offline" on its behalf.
    """
    host = os.environ.get("MQTT_HOST", "mosquitto")
    port = int(os.environ.get("MQTT_PORT", "1883"))
    client = paho.Client(
        paho.CallbackAPIVersion.VERSION2, client_id=client_id, protocol=paho.MQTTv5
    )
    status = status_topic(site, publisher) if site and publisher else None
    if status:
        client.will_set(status, b"offline", qos=1, retain=True)

    def _on_connect(c, _userdata, _flags, reason_code, _properties):
        if reason_code.is_failure:
            log.error("broker refused the connection: %s", reason_code)
            return
        log.info("connected to %s:%s", host, port)
        if status:
            c.publish(status, b"online", qos=1, retain=True)
        if on_connected:
            on_connected(c)  # subscribe here, so it is repeated after every reconnect

    client.on_connect = _on_connect
    client.reconnect_delay_set(min_delay=1, max_delay=30)
    client.connect_async(host, port, keepalive=30)
    client.loop_start()
    return client


def publish_telemetry(
    client: paho.Client,
    topic: str,
    payload: bytes,
    *,
    serial: str,
    seq: int,
    source: str,
    retain: bool,
) -> paho.MQTTMessageInfo:
    props = Properties(PacketTypes.PUBLISH)
    props.ContentType = "application/json"
    props.UserProperty = [("serial", serial), ("seq", str(seq)), ("source", source)]
    return client.publish(topic, payload, qos=1, retain=retain, properties=props)


def shutdown(client: paho.Client, site: Optional[str] = None, publisher: Optional[str] = None):
    """Says goodbye properly: a clean DISCONNECT discards the will, so publish 'offline' first."""
    if site and publisher and client.is_connected():
        client.publish(status_topic(site, publisher), b"offline", qos=1, retain=True).wait_for_publish(2)
    client.disconnect()
    client.loop_stop()

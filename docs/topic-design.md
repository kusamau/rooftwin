# Topic design (Lesson 3)

## Hierarchy

| Topic | Payload | QoS | Retained | Publisher |
|---|---|---|---|---|
| `solar/{site}/{kind}/{serial}/telemetry` | twin JSON (`$model`, `twinId`, `observedAt`, readings) | 1 | yes (live), no (replay) | bridge, replay |
| `solar/{site}/gateway/{publisher}/status` | `online` / `offline` | 1 | yes | bridge, replay (last will) |
| `solar/{site}/system/events/{event}` | event JSON | 1 | **no** | twin-api |

`kind` is `mppt` or `shunt`. Today: `site = home`.

## MQTT 5 properties on telemetry

| Property | Value | Why not in the payload |
|---|---|---|
| Content Type | `application/json` | transport concern |
| user `serial` | device serial | already in the topic; kept for consumers that re-publish |
| user `seq` | per-device counter, restarts at 1 with the publisher | gap detection; not a property of the asset |
| user `source` | `live` / `replay` | provenance; the recorder keeps only `live` |

The payload stays exactly what `TwinJson` accepts, so the information model never carries transport
fields. The cost: a consumer that ignores properties cannot tell replay from live.

## Why this shape

- **Stable things first** (site, kind, device), message class last. `solar/home/+/+/telemetry` is
  everything one site's twin needs; `solar/+/shunt/+/telemetry` is every battery monitor.
- **Serial, not twin id, in the topic.** The topic names the physical source. Replacing a device
  changes the topic, while the twin id (`shunt-1`, in the payload) names the role and survives.
- **One message per device snapshot**, not one topic per field: readings that were observed together
  stay together, and the bus-voltage check needs that.
- **No values in topic names**, no leading `/`, no spaces.

## A fleet of three sites

`solar/{site}/…` scales by adding a level value. Each site has `mppt`, `shunt` and (when one exists)
`charger`; a battery has no topic because nothing measures it individually. A per-site ACL is then one
prefix: `solar/site-2/#` (Lesson 9).

## Why not Sparkplug B (yet)

Sparkplug fixes the namespace (`spBv1.0/{group}/{type}/{edge}[/{device}]`), uses protobuf payloads and
defines birth/death state. It pays off when many vendors' edge nodes must be discovered by a host
that knows nothing about them. Here there is one gateway and a DTDL model already describing the
payload. We borrow the idea of a death notice (last will) and a sequence number.

## Known limits

- The broker is anonymous and bound to loopback. **Anyone who can connect can publish any reading.**
  twin-api limits the damage (allow-list, size, schema, timestamp) but cannot authenticate.
- A retained message is the last value ever sent, however old. Consumers must check `observedAt`.
- `observedAt` is the gateway's receive time: Instant Readout carries no timestamp.
- twin-api does not yet consume the gateway status topics or the `source` property.

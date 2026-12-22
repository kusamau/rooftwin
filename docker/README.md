# docker/

Dockerfiles for the containers that are not Java applications (Java modules are built with Jib).

| Directory | Lesson | Purpose |
|---|---|---|
| `edge/` | 3 | One Python image, three roles: BLE → MQTT bridge, replay simulator, Parquet recorder |
| `dtdl-validator/` | 2 | Validates `models/dtdl/` with Microsoft DTDLParser (WebAssembly build on Node) |
| `aas-validator/` | 2 | Validates `models/aas/Solar.json` against AAS metamodel V3.0 and V3.1 |


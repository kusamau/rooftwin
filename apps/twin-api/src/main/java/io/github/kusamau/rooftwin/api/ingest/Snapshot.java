package io.github.kusamau.rooftwin.api.ingest;

import io.github.kusamau.rooftwin.core.model.Telemetry;
import java.time.Instant;

/**
 * The last known telemetry of one device.
 *
 * @param serial device serial number
 * @param kind device kind
 * @param telemetry the reading
 * @param receivedAt when the twin received it (not when the device observed it)
 */
public record Snapshot(String serial, DeviceKind kind, Telemetry telemetry, Instant receivedAt) {}

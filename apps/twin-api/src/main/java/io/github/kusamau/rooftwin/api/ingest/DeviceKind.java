package io.github.kusamau.rooftwin.api.ingest;

import io.github.kusamau.rooftwin.core.model.MpptTelemetry;
import io.github.kusamau.rooftwin.core.model.SmartShuntTelemetry;
import io.github.kusamau.rooftwin.core.model.Telemetry;
import java.util.Arrays;
import java.util.Optional;

/** The kinds of device that publish telemetry, as they appear in the topic. */
public enum DeviceKind {
  /** Solar charge controller. */
  MPPT("mppt", "mppt-1", MpptTelemetry.class),
  /** Battery monitor. */
  SHUNT("shunt", "shunt-1", SmartShuntTelemetry.class);

  private final String topicLevel;
  private final String twinId;
  private final Class<? extends Telemetry> telemetryType;

  DeviceKind(String topicLevel, String twinId, Class<? extends Telemetry> telemetryType) {
    this.topicLevel = topicLevel;
    this.twinId = twinId;
    this.telemetryType = telemetryType;
  }

  /** Name used in topics and JSON. */
  public String topicLevel() {
    return topicLevel;
  }

  /** Twin identifier a message of this kind must carry. */
  public String twinId() {
    return twinId;
  }

  /** The only record type this kind may publish. */
  public Class<? extends Telemetry> telemetryType() {
    return telemetryType;
  }

  /** The kind for a topic level, or empty. */
  public static Optional<DeviceKind> fromTopicLevel(String level) {
    return Arrays.stream(values()).filter(k -> k.topicLevel.equals(level)).findFirst();
  }
}

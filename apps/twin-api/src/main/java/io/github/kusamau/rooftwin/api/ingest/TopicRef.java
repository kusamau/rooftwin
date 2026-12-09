package io.github.kusamau.rooftwin.api.ingest;

import java.util.Optional;

/**
 * A parsed telemetry topic: {@code solar/{site}/{kind}/{serial}/telemetry}.
 *
 * @param site site identifier
 * @param kind device kind
 * @param serial device serial number
 */
public record TopicRef(String site, DeviceKind kind, String serial) {

  /** Parses a topic, or empty if it is not a telemetry topic of a known kind. */
  public static Optional<TopicRef> parse(String topic) {
    if (topic == null) {
      return Optional.empty();
    }
    String[] levels = topic.split("/", -1);
    if (levels.length != 5 || !levels[0].equals("solar") || !levels[4].equals("telemetry")) {
      return Optional.empty();
    }
    if (levels[1].isEmpty() || levels[3].isEmpty()) {
      return Optional.empty();
    }
    return DeviceKind.fromTopicLevel(levels[2])
        .map(kind -> new TopicRef(levels[1], kind, levels[3]));
  }
}

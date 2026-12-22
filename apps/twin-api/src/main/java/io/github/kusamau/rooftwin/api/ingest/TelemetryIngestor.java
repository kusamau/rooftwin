package io.github.kusamau.rooftwin.api.ingest;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.kusamau.rooftwin.core.model.MpptTelemetry;
import io.github.kusamau.rooftwin.core.model.SmartShuntTelemetry;
import io.github.kusamau.rooftwin.core.model.Telemetry;
import io.github.kusamau.rooftwin.core.model.TwinJson;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * The trust boundary of the twin: everything arriving from the broker is checked here before it
 * becomes state. The broker is anonymous until Lesson 9, so none of these checks proves who sent a
 * message. They only bound what a wrong or hostile message can do.
 */
public final class TelemetryIngestor {

  static final int MAX_PAYLOAD_BYTES = 4096;

  /** Tolerated clock difference for observations that claim to be in the future. */
  static final Duration MAX_FUTURE = Duration.ofSeconds(60);

  /** What happened to a message. */
  public enum Outcome {
    /** Became the latest state of its device. */
    ACCEPTED,
    /** Valid, but older than what is already held. */
    OUT_OF_ORDER,
    /** Not a telemetry topic of this site. */
    BAD_TOPIC,
    /** Serial not configured, or configured as another kind. */
    UNKNOWN_DEVICE,
    /** Too big, not valid twin JSON, or not the model this device may publish. */
    BAD_PAYLOAD,
    /** Observation time too far ahead: accepting it would block all later updates. */
    FROM_THE_FUTURE
  }

  /**
   * Result of one message.
   *
   * @param outcome what happened
   * @param busVoltageChange set when the bus-voltage alarm was raised or cleared
   */
  public record Result(Outcome outcome, Optional<BusVoltageCheck.Report> busVoltageChange) {}

  private final String site;
  private final Map<String, DeviceKind> devices;
  private final TwinState state;
  private final BusVoltageCheck busVoltage;
  private final Clock clock;
  private final ObjectMapper json = TwinJson.mapper();
  private final Map<Outcome, LongAdder> counters = new ConcurrentHashMap<>();

  /**
   * Creates an ingestor.
   *
   * @param site the only site accepted
   * @param devices allow-list: serial number to kind
   * @param state where accepted snapshots go
   * @param busVoltage derived signal fed by accepted snapshots
   * @param clock time source
   */
  public TelemetryIngestor(
      String site,
      Map<String, DeviceKind> devices,
      TwinState state,
      BusVoltageCheck busVoltage,
      Clock clock) {
    this.site = site;
    this.devices = Map.copyOf(devices);
    this.state = state;
    this.busVoltage = busVoltage;
    this.clock = clock;
  }

  /** Handles one message. Never throws for bad input. */
  public Result accept(String topic, byte[] payload) {
    return accept(topic, payload, null);
  }

  /** Handles one message with its optional source. */
  public Result accept(String topic, byte[] payload, String source) {
    Optional<TopicRef> parsed = TopicRef.parse(topic).filter(t -> t.site().equals(site));
    if (parsed.isEmpty()) {
      return done(Outcome.BAD_TOPIC);
    }
    TopicRef ref = parsed.get();
    if (devices.get(ref.serial()) != ref.kind()) {
      return done(Outcome.UNKNOWN_DEVICE);
    }
    if (payload == null || payload.length > MAX_PAYLOAD_BYTES) {
      return done(Outcome.BAD_PAYLOAD);
    }
    Telemetry telemetry;
    try {
      telemetry = json.readValue(payload, Telemetry.class);
    } catch (IOException | IllegalArgumentException e) {
      return done(Outcome.BAD_PAYLOAD);
    }
    if (telemetry == null
        || !ref.kind().telemetryType().isInstance(telemetry)
        || !ref.kind().twinId().equals(telemetry.twinId())) {
      return done(Outcome.BAD_PAYLOAD);
    }
    Instant now = clock.instant();
    if (telemetry.observedAt().isAfter(now.plus(MAX_FUTURE))) {
      return done(Outcome.FROM_THE_FUTURE);
    }
    if (!state.offer(new Snapshot(ref.serial(), ref.kind(), telemetry, now, source))) {
      return done(Outcome.OUT_OF_ORDER);
    }
    count(Outcome.ACCEPTED);
    return new Result(Outcome.ACCEPTED, crossCheck(telemetry, now));
  }

  /** Messages seen so far, by outcome. */
  public Map<Outcome, Long> counts() {
    Map<Outcome, Long> copy = new TreeMap<>();
    counters.forEach((outcome, adder) -> copy.put(outcome, adder.sum()));
    return copy;
  }

  private Optional<BusVoltageCheck.Report> crossCheck(Telemetry telemetry, Instant now) {
    if (telemetry instanceof MpptTelemetry m) {
      return busVoltage.mppt(m.observedAt(), m.batteryVoltageV(), m.batteryCurrentA(), now);
    }
    if (telemetry instanceof SmartShuntTelemetry s) {
      return busVoltage.shunt(s.observedAt(), s.voltageV(), now);
    }
    return Optional.empty();
  }

  private Result done(Outcome outcome) {
    count(outcome);
    return new Result(outcome, Optional.empty());
  }

  private void count(Outcome outcome) {
    counters.computeIfAbsent(outcome, o -> new LongAdder()).increment();
  }
}

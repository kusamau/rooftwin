package io.github.kusamau.rooftwin.api.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.kusamau.rooftwin.api.ingest.TelemetryIngestor.Outcome;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class TelemetryIngestorTest {

  private static final Instant NOW = Instant.parse("2026-12-09T12:00:00Z");
  private static final String MPPT_TOPIC = "solar/home/mppt/M1/telemetry";
  private static final String SHUNT_TOPIC = "solar/home/shunt/S1/telemetry";

  private final TwinState state = new TwinState();
  private final TelemetryIngestor ingestor =
      new TelemetryIngestor(
          "home",
          Map.of("M1", DeviceKind.MPPT, "S1", DeviceKind.SHUNT),
          state,
          new BusVoltageCheck(
              new BusVoltageCheck.Settings(
                  Duration.ofSeconds(30), Duration.ofSeconds(3), 0.35, 0.0, 3)),
          Clock.fixed(NOW, ZoneOffset.UTC));

  private static byte[] mppt(Instant at, double volts) {
    return """
    {"$model":"dtmi:io:github:kusamau:rooftwin:MpptChargeController;1","twinId":"mppt-1",
     "observedAt":"%s","pvPowerW":200.0,"batteryVoltageV":%s,"batteryCurrentA":14.0,
     "chargeStateCode":3,"chargerErrorCode":0,"dailyEnergyKwh":0.4}
    """
        .formatted(at, volts)
        .getBytes(StandardCharsets.UTF_8);
  }

  private static byte[] shunt(Instant at, double volts) {
    return """
    {"$model":"dtmi:io:github:kusamau:rooftwin:SmartShunt;1","twinId":"shunt-1",
     "observedAt":"%s","voltageV":%s,"currentA":13.8,"alarmFlags":0}
    """
        .formatted(at, volts)
        .getBytes(StandardCharsets.UTF_8);
  }

  @Test
  @DisplayName("a valid message becomes the latest state, found by serial or twin id")
  void accepts() {
    assertEquals(Outcome.ACCEPTED, ingestor.accept(MPPT_TOPIC, mppt(NOW, 13.4)).outcome());
    assertTrue(state.find("M1").isPresent());
    assertTrue(state.find("mppt-1").isPresent());
  }

  @Test
  @DisplayName("an older retained message never overwrites a newer one")
  void outOfOrder() {
    ingestor.accept(MPPT_TOPIC, mppt(NOW, 13.4));
    assertEquals(
        Outcome.OUT_OF_ORDER,
        ingestor.accept(MPPT_TOPIC, mppt(NOW.minusSeconds(3600), 12.0)).outcome());
    assertEquals(NOW, state.find("M1").orElseThrow().telemetry().observedAt());
  }

  @Test
  @DisplayName("hostile or wrong input is counted and changes nothing")
  void rejects() {
    assertEquals(
        Outcome.BAD_TOPIC,
        ingestor.accept("solar/other/mppt/M1/telemetry", mppt(NOW, 13)).outcome());
    assertEquals(
        Outcome.UNKNOWN_DEVICE,
        ingestor.accept("solar/home/mppt/ZZ/telemetry", mppt(NOW, 13)).outcome());
    assertEquals(
        Outcome.UNKNOWN_DEVICE,
        ingestor.accept("solar/home/shunt/M1/telemetry", mppt(NOW, 13)).outcome());
    // A shunt message on the MPPT's topic.
    assertEquals(Outcome.BAD_PAYLOAD, ingestor.accept(MPPT_TOPIC, shunt(NOW, 13)).outcome());
    assertEquals(Outcome.BAD_PAYLOAD, ingestor.accept(MPPT_TOPIC, mppt(NOW, -1)).outcome());
    assertEquals(
        Outcome.BAD_PAYLOAD,
        ingestor.accept(MPPT_TOPIC, "null".getBytes(StandardCharsets.UTF_8)).outcome());
    assertEquals(Outcome.BAD_PAYLOAD, ingestor.accept(MPPT_TOPIC, new byte[5000]).outcome());
    assertEquals(
        Outcome.FROM_THE_FUTURE,
        ingestor.accept(MPPT_TOPIC, mppt(NOW.plusSeconds(3600), 13)).outcome());
    assertTrue(state.all().isEmpty());
    assertEquals(4L, ingestor.counts().get(Outcome.BAD_PAYLOAD));
  }

  @Test
  @DisplayName("a persistent voltage delta raises the alarm once")
  void raisesOnce() {
    int changes = 0;
    for (int i = 10; i > 0; i--) {
      Instant at = NOW.minusSeconds(i);
      ingestor.accept(MPPT_TOPIC, mppt(at, 13.9));
      if (ingestor.accept(SHUNT_TOPIC, shunt(at, 13.2)).busVoltageChange().isPresent()) {
        changes++;
      }
    }
    assertEquals(1, changes);
  }
}

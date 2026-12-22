package io.github.kusamau.rooftwin.api.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.kusamau.rooftwin.api.ingest.BusVoltageCheck.Status;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class BusVoltageCheckTest {

  private static final Instant T0 = Instant.parse("2026-12-09T12:00:00Z");

  private static BusVoltageCheck check(double expectedMilliOhm) {
    return new BusVoltageCheck(
        new BusVoltageCheck.Settings(
            Duration.ofSeconds(30), Duration.ofSeconds(3), 0.35, expectedMilliOhm, 3));
  }

  private static Optional<BusVoltageCheck.Report> feed(
      BusVoltageCheck check, int second, double deltaV, double amps) {
    Instant at = T0.plusSeconds(second);
    check.mppt(at, 13.0 + deltaV, amps, at);
    return check.shunt(at, 13.0, at);
  }

  @Test
  @DisplayName("no verdict until enough pairs")
  void insufficient() {
    BusVoltageCheck check = check(0);
    feed(check, 0, 0.5, 10);
    assertEquals(Status.INSUFFICIENT_DATA, check.report(T0).status());
  }

  @Test
  @DisplayName("readings too far apart are not paired")
  void skew() {
    BusVoltageCheck check = check(0);
    check.mppt(T0, 14.0, 10, T0);
    check.shunt(T0.plusSeconds(10), 13.0, T0.plusSeconds(10));
    assertEquals(0, check.report(T0.plusSeconds(10)).samples());
  }

  @Test
  @DisplayName("a calibrated path resistance removes the normal I x R drop")
  void compensates() {
    BusVoltageCheck check = check(15);
    for (int i = 0; i < 5; i++) {
      feed(check, i, 0.45, 28);
    }
    BusVoltageCheck.Report report = check.report(T0.plusSeconds(5));
    assertEquals(Status.NOMINAL, report.status());
    assertEquals(0.03, report.meanResidualV(), 1e-9);
    assertEquals(16.07, report.pathMilliOhmEstimate(), 0.01);
  }

  @Test
  @DisplayName("raise, hold inside the hysteresis band, then clear")
  void hysteresis() {
    BusVoltageCheck check = check(0);
    int second = 0;
    Optional<BusVoltageCheck.Report> change = Optional.empty();
    for (; second < 3; second++) {
      change = feed(check, second, 0.50, 20);
    }
    assertEquals(Status.MISMATCH, change.orElseThrow().status());
    // 0.30 V is below the threshold (0.35) but above the clear level (0.2625).
    for (second = 40; second < 45; second++) {
      assertTrue(feed(check, second, 0.30, 20).isEmpty());
    }
    boolean cleared = false;
    for (second = 80; second < 85; second++) {
      cleared |= feed(check, second, 0.05, 20).map(r -> r.status() == Status.NOMINAL).orElse(false);
    }
    assertTrue(cleared);
  }

  @Test
  @DisplayName("at low current the resistance is not estimated, and old pairs leave the window")
  void lowCurrentAndExpiry() {
    BusVoltageCheck check = check(0);
    feed(check, 0, 0.01, 0.3);
    assertNull(check.report(T0).pathMilliOhmEstimate());
    assertEquals(0, check.report(T0.plusSeconds(31)).samples());
  }
}

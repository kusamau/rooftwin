package io.github.kusamau.rooftwin.api.ingest;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;

/**
 * Compares the two independent readings of the bus voltage: the MPPT's and the SmartShunt's.
 *
 * <p>They are not measured at the same electrical point, so a delta is normal and grows with charge
 * current (V = I x R of cables, breaker and joints). The check therefore subtracts the expected
 * drop and reports the <em>residual</em>. With no expected resistance configured (0), the residual
 * is the raw delta.
 *
 * <p>Samples are paired only when both were observed within {@code maxSkew} of each other, then
 * averaged over a sliding window. Thread-safe.
 */
public final class BusVoltageCheck {

  /** Below this current, delta / current is dominated by the 10 mV reading resolution. */
  static final double MIN_CURRENT_FOR_RESISTANCE_A = 5.0;

  /** An alarm clears only below this fraction of the threshold, so that it does not chatter. */
  static final double CLEAR_FRACTION = 0.75;

  /** Outcome of the check. */
  public enum Status {
    /** Not enough paired samples in the window. */
    INSUFFICIENT_DATA,
    /** Residual within the threshold. */
    NOMINAL,
    /** Residual beyond the threshold. */
    MISMATCH
  }

  /**
   * Settings.
   *
   * @param window averaging window
   * @param maxSkew largest time difference between two readings that are paired
   * @param thresholdV residual that raises the alarm, in volts
   * @param expectedPathMilliOhm calibrated resistance between the two measuring points
   * @param minSamples pairs needed before judging
   */
  public record Settings(
      Duration window,
      Duration maxSkew,
      double thresholdV,
      double expectedPathMilliOhm,
      int minSamples) {

    /** Validates the settings. */
    public Settings {
      if (window.isNegative() || window.isZero() || maxSkew.isNegative()) {
        throw new IllegalArgumentException("window must be > 0 and maxSkew >= 0");
      }
      if (!(thresholdV > 0) || !(expectedPathMilliOhm >= 0) || minSamples < 1) {
        throw new IllegalArgumentException("invalid bus-voltage-check settings: threshold, R, n");
      }
    }
  }

  /**
   * What the check currently says. Averages are null without data.
   *
   * @param status outcome
   * @param samples paired samples in the window
   * @param meanDeltaV mean of (MPPT voltage - shunt voltage)
   * @param meanChargeCurrentA mean MPPT charge current
   * @param meanResidualV mean delta minus the expected drop
   * @param pathMilliOhmEstimate delta / current, null at low current
   * @param thresholdV configured threshold
   */
  public record Report(
      Status status,
      int samples,
      Double meanDeltaV,
      Double meanChargeCurrentA,
      Double meanResidualV,
      Double pathMilliOhmEstimate,
      double thresholdV) {}

  private record Reading(Instant at, double volts, double amps) {}

  private record Pair(Instant at, double deltaV, double amps) {}

  private final Settings settings;
  private final Deque<Pair> pairs = new ArrayDeque<>();
  private Reading mppt;
  private Reading shunt;
  private boolean alarmed;

  /** Creates a check. */
  public BusVoltageCheck(Settings settings) {
    this.settings = settings;
  }

  /** Adds an MPPT reading. Returns a report when the alarm state changes. */
  public synchronized Optional<Report> mppt(
      Instant at, double volts, double chargeAmps, Instant now) {
    mppt = new Reading(at, volts, chargeAmps);
    return pairAndEvaluate(now);
  }

  /** Adds a SmartShunt reading. Returns a report when the alarm state changes. */
  public synchronized Optional<Report> shunt(Instant at, double volts, Instant now) {
    shunt = new Reading(at, volts, 0.0);
    return pairAndEvaluate(now);
  }

  /** The current view, ignoring pairs that have left the window. */
  public synchronized Report report(Instant now) {
    Instant oldest = now.minus(settings.window());
    pairs.removeIf(p -> p.at().isBefore(oldest));
    int n = pairs.size();
    if (n == 0) {
      return new Report(Status.INSUFFICIENT_DATA, 0, null, null, null, null, settings.thresholdV());
    }
    double delta = pairs.stream().mapToDouble(Pair::deltaV).average().orElseThrow();
    double amps = pairs.stream().mapToDouble(Pair::amps).average().orElseThrow();
    double residual = delta - amps * settings.expectedPathMilliOhm() / 1000.0;
    Double milliOhm = amps >= MIN_CURRENT_FOR_RESISTANCE_A ? delta / amps * 1000.0 : null;
    Status status;
    if (n < settings.minSamples()) {
      status = Status.INSUFFICIENT_DATA;
    } else {
      double limit = settings.thresholdV() * (alarmed ? CLEAR_FRACTION : 1.0);
      status = Math.abs(residual) > limit ? Status.MISMATCH : Status.NOMINAL;
    }
    return new Report(status, n, delta, amps, residual, milliOhm, settings.thresholdV());
  }

  private Optional<Report> pairAndEvaluate(Instant now) {
    if (mppt == null || shunt == null) {
      return Optional.empty();
    }
    if (Duration.between(mppt.at(), shunt.at()).abs().compareTo(settings.maxSkew()) > 0) {
      return Optional.empty();
    }
    Instant at = mppt.at().isAfter(shunt.at()) ? mppt.at() : shunt.at();
    pairs.add(new Pair(at, mppt.volts() - shunt.volts(), mppt.amps()));
    // Each reading is used once, so a slow device does not get counted several times.
    mppt = null;
    shunt = null;
    Report report = report(now);
    if (report.status() == Status.INSUFFICIENT_DATA) {
      return Optional.empty();
    }
    boolean mismatch = report.status() == Status.MISMATCH;
    if (mismatch == alarmed) {
      return Optional.empty();
    }
    alarmed = mismatch;
    return Optional.of(report);
  }
}

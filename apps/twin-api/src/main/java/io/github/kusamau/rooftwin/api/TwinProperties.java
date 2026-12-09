package io.github.kusamau.rooftwin.api;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration under the {@code rooftwin} prefix (defaults in {@code application.yml}).
 *
 * @param site the site this instance twins
 * @param mqttUri broker URI
 * @param staleAfter age after which a snapshot is reported as stale
 * @param devices allow-list of devices
 * @param busVoltage settings of the bus-voltage check
 */
@ConfigurationProperties("rooftwin")
public record TwinProperties(
    String site, String mqttUri, Duration staleAfter, List<Device> devices, BusVoltage busVoltage) {

  /**
   * One configured device.
   *
   * @param serial serial number
   * @param kind {@code mppt} or {@code shunt}
   */
  public record Device(String serial, String kind) {}

  /**
   * Bus-voltage check settings.
   *
   * @param window averaging window
   * @param maxSkew largest time difference between paired readings
   * @param thresholdV alarm threshold in volts
   * @param expectedPathMilliOhm calibrated resistance between the measuring points
   * @param minSamples pairs needed before judging
   */
  public record BusVoltage(
      Duration window,
      Duration maxSkew,
      double thresholdV,
      double expectedPathMilliOhm,
      int minSamples) {}
}

package io.github.kusamau.rooftwin.api;

import io.github.kusamau.rooftwin.api.ingest.BusVoltageCheck;
import io.github.kusamau.rooftwin.api.ingest.DeviceKind;
import io.github.kusamau.rooftwin.api.ingest.TelemetryIngestor;
import io.github.kusamau.rooftwin.api.ingest.TwinState;
import java.time.Clock;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Builds the framework-free objects from configuration. */
@Configuration
class IngestConfig {

  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }

  @Bean
  TwinState twinState() {
    return new TwinState();
  }

  @Bean
  BusVoltageCheck busVoltageCheck(TwinProperties properties) {
    TwinProperties.BusVoltage b = properties.busVoltage();
    return new BusVoltageCheck(
        new BusVoltageCheck.Settings(
            b.window(), b.maxSkew(), b.thresholdV(), b.expectedPathMilliOhm(), b.minSamples()));
  }

  @Bean
  TelemetryIngestor telemetryIngestor(
      TwinProperties properties, TwinState state, BusVoltageCheck check, Clock clock) {
    Map<String, DeviceKind> devices =
        properties.devices().stream()
            .collect(
                Collectors.toMap(
                    TwinProperties.Device::serial,
                    d ->
                        DeviceKind.fromTopicLevel(d.kind())
                            .orElseThrow(
                                () -> new IllegalArgumentException("unknown kind " + d.kind()))));
    return new TelemetryIngestor(properties.site(), devices, state, check, clock);
  }
}

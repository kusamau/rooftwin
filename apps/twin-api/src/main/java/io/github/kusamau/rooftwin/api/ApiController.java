package io.github.kusamau.rooftwin.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.kusamau.rooftwin.api.ingest.BusVoltageCheck;
import io.github.kusamau.rooftwin.api.ingest.Snapshot;
import io.github.kusamau.rooftwin.api.ingest.TelemetryIngestor;
import io.github.kusamau.rooftwin.api.ingest.TwinState;
import io.github.kusamau.rooftwin.core.model.Telemetry;
import io.github.kusamau.rooftwin.core.model.TwinJson;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Read-only REST view of the twin.
 *
 * <p>Responses are written with {@link TwinJson} (Jackson 2) and returned as strings, so that the
 * REST form of telemetry is the same as the wire form, whatever JSON library the web stack uses.
 */
@RestController
class ApiController {

  /** A device as the API shows it. Age and staleness make old retained data visible. */
  record DeviceView(
      String serial,
      String kind,
      String source,
      Instant receivedAt,
      long ageSeconds,
      boolean stale,
      Telemetry telemetry) {}

  record SiteView(String id, List<DeviceView> devices) {}

  private final TwinProperties properties;
  private final TwinState state;
  private final BusVoltageCheck busVoltage;
  private final TelemetryIngestor ingestor;
  private final Clock clock;
  private final ObjectMapper json = TwinJson.mapper();

  ApiController(
      TwinProperties properties,
      TwinState state,
      BusVoltageCheck busVoltage,
      TelemetryIngestor ingestor,
      Clock clock) {
    this.properties = properties;
    this.state = state;
    this.busVoltage = busVoltage;
    this.ingestor = ingestor;
    this.clock = clock;
  }

  @GetMapping(value = "/api/devices/{id}/latest", produces = MediaType.APPLICATION_JSON_VALUE)
  String latest(@PathVariable("id") String id) {
    Snapshot snapshot =
        state.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    return write(view(snapshot));
  }

  @GetMapping(value = "/api/sites/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
  String site(@PathVariable("id") String id) {
    requireSite(id);
    return write(new SiteView(id, state.all().stream().map(this::view).toList()));
  }

  @GetMapping(
      value = "/api/sites/{id}/bus-voltage-check",
      produces = MediaType.APPLICATION_JSON_VALUE)
  String busVoltageCheck(@PathVariable("id") String id) {
    requireSite(id);
    return write(busVoltage.report(clock.instant()));
  }

  @GetMapping(value = "/api/ingest/stats", produces = MediaType.APPLICATION_JSON_VALUE)
  String stats() {
    return write(ingestor.counts());
  }

  private void requireSite(String id) {
    if (!properties.site().equals(id)) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
  }

  private DeviceView view(Snapshot s) {
    Duration age = Duration.between(s.telemetry().observedAt(), clock.instant());
    return new DeviceView(
        s.serial(),
        s.kind().topicLevel(),
        s.source(),
        s.receivedAt(),
        Math.max(0, age.toSeconds()),
        age.compareTo(properties.staleAfter()) > 0,
        s.telemetry());
  }

  private String write(Object value) {
    try {
      return json.writeValueAsString(value);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }
}

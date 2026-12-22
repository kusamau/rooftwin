package io.github.kusamau.rooftwin.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.kusamau.rooftwin.api.ingest.TwinState;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.eclipse.paho.mqttv5.client.IMqttToken;
import org.eclipse.paho.mqttv5.client.MqttCallback;
import org.eclipse.paho.mqttv5.client.MqttClient;
import org.eclipse.paho.mqttv5.client.MqttDisconnectResponse;
import org.eclipse.paho.mqttv5.client.persist.MemoryPersistence;
import org.eclipse.paho.mqttv5.common.MqttException;
import org.eclipse.paho.mqttv5.common.MqttMessage;
import org.eclipse.paho.mqttv5.common.packet.MqttProperties;
import org.eclipse.paho.mqttv5.common.packet.UserProperty;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.DockerImageName;

/** End to end: a real Mosquitto, the real application, MQTT in, HTTP and MQTT out. */
class TwinApiIntegrationTest {

  private final HttpClient http = HttpClient.newHttpClient();

  @Test
  @DisplayName("MQTT telemetry is served over HTTP, and a voltage mismatch raises an event")
  void endToEnd() throws Exception {
    // Skipping is acceptable on a laptop without a Docker socket, never in CI.
    if (System.getenv("CI") == null) {
      assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "Docker not available");
    }
    try (GenericContainer<?> broker =
        new GenericContainer<>(DockerImageName.parse("eclipse-mosquitto:2"))
            .withCopyToContainer(
                Transferable.of("listener 1883 0.0.0.0\nallow_anonymous true\n"),
                "/mosquitto/config/mosquitto.conf")
            .withExposedPorts(1883)) {
      broker.start();
      String uri = "tcp://" + broker.getHost() + ":" + broker.getMappedPort(1883);

      BlockingQueue<String> events = new LinkedBlockingQueue<>();
      MqttClient client = new MqttClient(uri, "test", new MemoryPersistence());
      client.setCallback(new Collector(events));
      client.connect();
      client.subscribe("solar/home/system/events/#", 1);

      try (ConfigurableApplicationContext app =
          SpringApplication.run(
              TwinApiApplication.class, "--server.port=0", "--rooftwin.mqtt-uri=" + uri)) {
        String base = "http://localhost:" + app.getEnvironment().getProperty("local.server.port");

        // Retained, so it does not matter whether the application has subscribed yet.
        Instant start = Instant.now().minusSeconds(10);
        publish(client, "mppt/HQ223242XYT", mppt(start), "ble");
        await(base + "/api/devices/HQ223242XYT/latest", "\"source\":\"ble\"");
        assertEquals(
            "ble", app.getBean(TwinState.class).find("HQ223242XYT").orElseThrow().source());
        await(base + "/api/sites/home", "\"source\":\"ble\"");

        for (int i = 1; i <= 8; i++) {
          publish(client, "shunt/HQ2435GMKJX", shunt(start.plusSeconds(i)));
          publish(client, "mppt/HQ223242XYT", mppt(start.plusSeconds(i)));
          Thread.sleep(100);
        }

        await(base + "/api/sites/home/bus-voltage-check", "\"status\":\"MISMATCH\"");
        await(base + "/api/sites/home", "HQ2435GMKJX");
        await(base + "/api/devices/HQ223242XYT/latest", "\"source\":\"unknown\"");
        assertEquals(
            "unknown", app.getBean(TwinState.class).find("HQ223242XYT").orElseThrow().source());
        String event = events.poll(10, TimeUnit.SECONDS);
        assertTrue(event != null && event.contains("MISMATCH"), "event was " + event);
        assertEquals(404, get(base + "/api/devices/nobody/latest").statusCode());
      } finally {
        client.disconnect();
        client.close();
      }
    }
  }

  private static String mppt(Instant at) {
    return """
    {"$model":"dtmi:io:github:kusamau:rooftwin:MpptChargeController;1","twinId":"mppt-1",\
    "observedAt":"%s","pvPowerW":280.0,"batteryVoltageV":14.0,"batteryCurrentA":20.0,\
    "chargeStateCode":3,"chargerErrorCode":0,"dailyEnergyKwh":0.4}\
    """
        .formatted(at);
  }

  private static String shunt(Instant at) {
    return """
    {"$model":"dtmi:io:github:kusamau:rooftwin:SmartShunt;1","twinId":"shunt-1",\
    "observedAt":"%s","voltageV":13.3,"currentA":19.8,"alarmFlags":0}\
    """
        .formatted(at);
  }

  private static void publish(MqttClient client, String device, String json) throws MqttException {
    publish(client, device, json, null);
  }

  private static void publish(MqttClient client, String device, String json, String source)
      throws MqttException {
    MqttMessage message = new MqttMessage(json.getBytes(StandardCharsets.UTF_8));
    message.setQos(1);
    message.setRetained(true);
    if (source != null) {
      MqttProperties properties = new MqttProperties();
      properties.setUserProperties(List.of(new UserProperty("source", source)));
      message.setProperties(properties);
    }
    client.publish("solar/home/" + device + "/telemetry", message);
  }

  private HttpResponse<String> get(String url) throws Exception {
    return http.send(
        HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5)).build(),
        HttpResponse.BodyHandlers.ofString());
  }

  private void await(String url, String expected) throws Exception {
    Instant deadline = Instant.now().plusSeconds(20);
    String last = "";
    while (Instant.now().isBefore(deadline)) {
      HttpResponse<String> response = get(url);
      last = response.statusCode() + " " + response.body();
      if (response.statusCode() == 200 && response.body().contains(expected)) {
        return;
      }
      Thread.sleep(200);
    }
    throw new AssertionError(url + " never contained " + expected + "; last: " + last);
  }

  private record Collector(BlockingQueue<String> messages) implements MqttCallback {
    @Override
    public void messageArrived(String topic, MqttMessage message) {
      messages.add(new String(message.getPayload(), StandardCharsets.UTF_8));
    }

    @Override
    public void disconnected(MqttDisconnectResponse response) {}

    @Override
    public void mqttErrorOccurred(MqttException exception) {}

    @Override
    public void deliveryComplete(IMqttToken token) {}

    @Override
    public void connectComplete(boolean reconnect, String serverUri) {}

    @Override
    public void authPacketArrived(int reasonCode, MqttProperties properties) {}
  }
}

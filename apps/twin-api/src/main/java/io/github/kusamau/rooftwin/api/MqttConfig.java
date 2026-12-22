package io.github.kusamau.rooftwin.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.kusamau.rooftwin.api.ingest.BusVoltageCheck;
import io.github.kusamau.rooftwin.api.ingest.TelemetryIngestor;
import io.github.kusamau.rooftwin.core.model.TwinJson;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.eclipse.paho.mqttv5.client.MqttConnectionOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.integration.channel.DirectChannel;
import org.springframework.integration.dsl.IntegrationFlow;
import org.springframework.integration.mqtt.inbound.Mqttv5PahoMessageDrivenChannelAdapter;
import org.springframework.integration.mqtt.outbound.Mqttv5PahoMessageHandler;
import org.springframework.integration.mqtt.support.MqttHeaderMapper;
import org.springframework.integration.mqtt.support.MqttHeaders;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageHandler;
import org.springframework.messaging.support.MessageBuilder;

/** MQTT 5 in (telemetry) and out (events), with Spring Integration. */
@Configuration
class MqttConfig {

  private static final Logger LOG = LoggerFactory.getLogger(MqttConfig.class);

  private static MqttConnectionOptions options(TwinProperties properties) {
    MqttConnectionOptions options = new MqttConnectionOptions();
    options.setServerURIs(new String[] {properties.mqttUri()});
    options.setAutomaticReconnect(true);
    // No session to resume: retained messages give the latest state after a reconnect.
    options.setCleanStart(true);
    return options;
  }

  private static String clientId(String role) {
    return "twin-api-" + role + "-" + UUID.randomUUID().toString().substring(0, 8);
  }

  @Bean
  MessageChannel busEvents() {
    return new DirectChannel();
  }

  @Bean
  IntegrationFlow eventsOut(TwinProperties properties) {
    Mqttv5PahoMessageHandler handler =
        new Mqttv5PahoMessageHandler(options(properties), clientId("out"));
    handler.setDefaultTopic("solar/" + properties.site() + "/system/events/bus-voltage-mismatch");
    handler.setDefaultQos(1);
    // An event is an occurrence, not a state: never retained.
    handler.setDefaultRetained(false);
    handler.setAsync(true);
    return IntegrationFlow.from(busEvents()).handle(handler).get();
  }

  @Bean
  IntegrationFlow telemetryIn(TwinProperties properties, TelemetryIngestor ingestor) {
    Mqttv5PahoMessageDrivenChannelAdapter adapter =
        new Mqttv5PahoMessageDrivenChannelAdapter(
            options(properties), clientId("in"), "solar/" + properties.site() + "/+/+/telemetry");
    adapter.setQos(1);
    MqttHeaderMapper headerMapper = new MqttHeaderMapper();
    headerMapper.setInboundHeaderNames("source");
    adapter.setHeaderMapper(headerMapper);
    ObjectMapper json = TwinJson.mapper();
    MessageChannel events = busEvents();
    MessageHandler handler =
        message -> {
          String topic = message.getHeaders().get(MqttHeaders.RECEIVED_TOPIC, String.class);
          Object payload = message.getPayload();
          byte[] bytes =
              payload instanceof byte[] raw
                  ? raw
                  : String.valueOf(payload).getBytes(StandardCharsets.UTF_8);
          TelemetryIngestor.Result result =
              ingestor.accept(topic, bytes, message.getHeaders().get("source", String.class));
          result.busVoltageChange().ifPresent(report -> publish(events, json, report));
        };
    return IntegrationFlow.from(adapter).handle(handler).get();
  }

  private static void publish(
      MessageChannel events, ObjectMapper json, BusVoltageCheck.Report report) {
    LOG.warn("bus-voltage check is now {}: residual {} V", report.status(), report.meanResidualV());
    try {
      events.send(MessageBuilder.withPayload(json.writeValueAsBytes(report)).build());
    } catch (JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }
}

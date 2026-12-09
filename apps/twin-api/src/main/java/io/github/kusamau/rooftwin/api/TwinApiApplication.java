package io.github.kusamau.rooftwin.api;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** Entry point. */
@SpringBootApplication
@ConfigurationPropertiesScan
public class TwinApiApplication {

  /** Starts the application. */
  public static void main(String[] args) {
    SpringApplication.run(TwinApiApplication.class, args);
  }
}

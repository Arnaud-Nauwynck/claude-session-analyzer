package ccsa.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** The Spring Boot application: REST API, background jobs and static hosting of the web UI. */
@SpringBootApplication
@ConfigurationPropertiesScan
public class Server {
  /** Default HTTP port. */
  public static final int DEFAULT_PORT = 7878;

  public static void main(String[] args) {
    SpringApplication.run(Server.class, args);
  }
}

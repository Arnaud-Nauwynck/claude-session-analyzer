package ccsa.server.config;

import ccsa.store.Database;
import java.nio.file.Path;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Opens the shared H2 database (and migrates it) once per server process. */
@Configuration(proxyBeanMethods = false)
public class StoreConfiguration {

  @Bean(destroyMethod = "close")
  Database database(CcsaProperties props) {
    String home = props.home();
    Path dir = home == null || home.isBlank() ? Database.defaultHome() : Path.of(home);
    return Database.open(dir);
  }
}

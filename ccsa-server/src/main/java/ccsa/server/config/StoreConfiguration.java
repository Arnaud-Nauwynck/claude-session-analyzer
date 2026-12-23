package ccsa.server.config;

import ccsa.store.Database;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Opens the shared H2 database (and migrates it) once per server process. */
@Configuration(proxyBeanMethods = false)
public class StoreConfiguration {

  @Bean(destroyMethod = "close")
  Database database(CcsaProperties props) {
    return Database.open(props.homeDir());
  }
}

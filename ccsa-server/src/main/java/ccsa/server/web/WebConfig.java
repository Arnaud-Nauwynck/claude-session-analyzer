package ccsa.server.web;

import ccsa.server.config.CcsaProperties;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.ResourceResolver;
import org.springframework.web.servlet.resource.ResourceResolverChain;

/**
 * CORS for the web origin, and static hosting of the Angular build from {@code classpath:/static}
 * with an SPA fallback to {@code index.html} for client routes.
 */
@Configuration(proxyBeanMethods = false)
public class WebConfig implements WebMvcConfigurer {

  private final CcsaProperties props;

  public WebConfig(CcsaProperties props) {
    this.props = props;
  }

  @Override
  public void addCorsMappings(CorsRegistry registry) {
    registry
        .addMapping("/api/**")
        .allowedOrigins(props.corsOrigin())
        .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
        .allowedHeaders("Authorization", "Content-Type", "Accept")
        .exposedHeaders("X-Ccsa-Reveal")
        .maxAge(3600);
  }

  @Override
  public void addResourceHandlers(ResourceHandlerRegistry registry) {
    registry
        .addResourceHandler("/**")
        .addResourceLocations("classpath:/static/")
        .resourceChain(true)
        .addResolver(new SpaFallbackResolver());
  }

  /** Serves a static file when it exists; otherwise a client route gets {@code index.html}. */
  static final class SpaFallbackResolver implements ResourceResolver {

    @Override
    public Resource resolveResource(
        HttpServletRequest request,
        String requestPath,
        List<? extends Resource> locations,
        ResourceResolverChain chain) {
      if (isApiPath(requestPath)) {
        return null;
      }
      Resource found = chain.resolveResource(request, requestPath, locations);
      if (found == null && requestPath.indexOf('.') < 0) {
        found = chain.resolveResource(request, "index.html", locations);
      }
      return found;
    }

    @Override
    public String resolveUrlPath(
        String resourcePath, List<? extends Resource> locations, ResourceResolverChain chain) {
      return chain.resolveUrlPath(resourcePath, locations);
    }

    static boolean isApiPath(String path) {
      return path.startsWith("api/") || path.startsWith("actuator") || path.startsWith("v3/");
    }
  }
}

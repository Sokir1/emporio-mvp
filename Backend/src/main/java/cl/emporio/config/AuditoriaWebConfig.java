package cl.emporio.config;

import cl.emporio.security.AuditoriaWebInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Registra la auditoría de acciones sensibles manejadas por el controlador MVC. */
@Configuration
public class AuditoriaWebConfig implements WebMvcConfigurer {

    private final AuditoriaWebInterceptor interceptor;

    public AuditoriaWebConfig(AuditoriaWebInterceptor interceptor) {
        this.interceptor = interceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(interceptor);
    }
}

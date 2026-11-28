package cl.emporio.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Reglas específicas para los endpoints de actuator.
 *
 * <p>Se mantiene en un archivo nuevo para no chocar con la tarea de seguridad,
 * que es dueña de {@code SecurityConfig}. La cadena se evalúa antes que la
 * general (orden 0) y solo aplica a {@code /actuator/**}:</p>
 * <ul>
 *   <li>{@code health} (y los probes liveness/readiness) es público, pero
 *       {@code management.endpoint.health.show-details=when-authorized} hace
 *       que un anónimo solo vea {@code {"status":"UP"}};</li>
 *   <li>{@code info}, {@code metrics} y {@code prometheus} exigen rol ADMIN;</li>
 *   <li>se habilita HTTP Basic para que un scraper de Prometheus pueda
 *       autenticarse sin sesión ni CSRF (siempre detrás de TLS).</li>
 * </ul>
 */
@Configuration
public class ActuatorSecurityConfig {

    @Bean
    @Order(0)
    SecurityFilterChain actuatorSecurity(HttpSecurity http) throws Exception {
        return http
                .securityMatcher("/actuator/**")
                .authorizeHttpRequests(a -> a
                        .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        .anyRequest().hasRole("ADMIN"))
                .httpBasic(basic -> { })
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable())
                .build();
    }
}

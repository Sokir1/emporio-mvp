package cl.emporio.api;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Metadatos de la especificación OpenAPI 3 expuesta en {@code /v3/api-docs}.
 *
 * <p>La documentación interactiva queda en {@code /swagger-ui.html}. Ambos recursos
 * requieren una sesión autenticada, igual que el resto de la aplicación.</p>
 */
@Configuration
public class OpenApiConfig {

    @Bean
    OpenAPI emporioOpenApi() {
        return new OpenAPI().info(new Info()
            .title("Emporio API")
            .version("3.0.0")
            .description("""
                API REST versionada del Emporio Frutos Secos y Quesos de Ovalle.

                Expone el catálogo con existencias disponibles, el detalle de producto con
                sus lotes, las alertas de stock bajo y vencimiento próximo, las ventas
                recientes, la creación de ventas por FEFO, el historial de movimientos y una
                auditoría de conciliación de stock.

                Autenticación: sesión de la aplicación (cookie JSESSIONID). Las escrituras
                requieren además el token CSRF que entrega `GET /api/v1/csrf`; se reenvía en
                la cabecera `X-XSRF-TOKEN` o en el parámetro `_csrf`. Los errores usan
                RFC 7807 (`application/problem+json`).
                """)
            .license(new License().name("Uso privado del Emporio")));
    }
}

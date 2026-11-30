package cl.emporio;

import cl.emporio.security.LoginAttemptService;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Pruebas del endurecimiento de seguridad: cabeceras, CSRF, autorización por rol,
 * bloqueo de login y página 403 propia. Usa una base H2 propia y un umbral de intentos
 * bajo para poder provocar el bloqueo sin afectar a {@link InventoryTest}.
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:emporio-seguridad;MODE=MariaDB;DB_CLOSE_DELAY=-1",
    "emporio.admin.password=Clave-De-Prueba-123",
    "emporio.security.login.max-intentos=3",
    "emporio.security.login.bloqueo=PT5M"
})
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SecurityTest {

    @Autowired MockMvc mvc;
    @Autowired LoginAttemptService intentos;

    /**
     * Se ejecuta primero: el postprocessor {@code csrf()} de Spring Security Test reemplaza
     * el repositorio del CsrfFilter por uno de sesión para el resto del contexto, así que la
     * comprobación de la cookie XSRF-TOKEN solo es válida antes de usarlo.
     */
    @Test @Order(1) void csrfTokenIsExposedToJavascript() throws Exception {
        mvc.perform(get("/login"))
            .andExpect(status().isOk())
            .andExpect(cookie().exists("XSRF-TOKEN"))
            .andExpect(cookie().httpOnly("XSRF-TOKEN", false))
            .andExpect(request().attribute("_csrf", org.hamcrest.Matchers.notNullValue()));
    }

    @Test @Order(2) void loginPageSendsHardenedHeaders() throws Exception {
        mvc.perform(get("/login"))
            .andExpect(status().isOk())
            .andExpect(header().string("Content-Security-Policy", containsString("default-src 'self'")))
            .andExpect(header().string("Content-Security-Policy", containsString("frame-ancestors 'self'")))
            .andExpect(header().string("Content-Security-Policy", containsString("object-src 'none'")))
            .andExpect(header().string("X-Frame-Options", "SAMEORIGIN"))
            .andExpect(header().string("Referrer-Policy", "no-referrer"))
            .andExpect(header().string("Permissions-Policy", containsString("camera=()")))
            .andExpect(header().doesNotExist("Strict-Transport-Security"));
    }

    @Test @Order(3) void anonymousIsRedirectedToLogin() throws Exception {
        mvc.perform(get("/productos"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrlPattern("**/login"));
    }

    @Test @Order(4) void deniedAccessUsesOwnPageAndJsonGets401() throws Exception {
        mvc.perform(get("/entradas/nueva").with(user("vendedor").roles("VENTAS")))
            .andExpect(status().isForbidden())
            .andExpect(content().string(containsString("No tienes permiso")));
        mvc.perform(get("/entradas/nueva").with(user("vendedor").roles("VENTAS"))
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isUnauthorized())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.error").value("no_autorizado"));
    }

    @Test @Order(5) void blocksAfterConfiguredFailuresAndShowsClearMessage() throws Exception {
        String usuario = "intruso-seguridad";
        for (int intento = 0; intento < 3; intento++) {
            var resultado = mvc.perform(post("/login").with(csrf())
                .param("username", usuario).param("password", "contrasena-incorrecta"));
            if (intento < 2) {
                resultado.andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/login?error"));
            } else {
                resultado.andExpect(status().is3xxRedirection())
                    .andExpect(redirectedUrl("/login/bloqueado?minutos=5"));
            }
        }
        assertThat(intentos.estaBloqueado(usuario, "127.0.0.1")).isTrue();

        // Los intentos posteriores siguen bloqueados, sin volver a contar.
        mvc.perform(post("/login").with(csrf())
                .param("username", usuario).param("password", "contrasena-incorrecta"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/login/bloqueado?minutos=5"));

        mvc.perform(get("/login/bloqueado").param("minutos", "5"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Demasiados intentos fallidos")));
    }

    @Test @Order(6) void successfulLoginWorksAndClearsAttempts() throws Exception {
        mvc.perform(post("/login").with(csrf())
                .param("username", "admin").param("password", "Clave-De-Prueba-123"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/"));
        assertThat(intentos.estaBloqueadoUsuario("admin")).isFalse();
    }

    /**
     * Un 404 de negocio conserva su estado, muestra un mensaje amable y agrega la
     * referencia del requestId que deja CorrelationIdFilter. No filtra la excepción.
     */
    @Test @Order(7) void notFoundShowsFriendlyPageWithRequestReference() throws Exception {
        mvc.perform(get("/productos/999999").with(user("admin").roles("ADMIN")))
            .andExpect(status().isNotFound())
            .andExpect(header().exists("X-Request-Id"))
            .andExpect(content().string(containsString("No encontramos lo que buscabas")))
            .andExpect(content().string(containsString("Referencia:")));
    }
}

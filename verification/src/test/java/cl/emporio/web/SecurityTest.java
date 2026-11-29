package cl.emporio.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Pruebas de la configuración de seguridad HTTP: rutas públicas y privadas, CSRF, roles,
 * cierre de sesión y cabeceras de seguridad.
 */
@DisplayName("Seguridad web de Emporio")
class SecurityTest extends WebTestSupport {

    @Test
    @DisplayName("El login es público y las rutas privadas redirigen al login sin sesión")
    void rutasPublicasYPrivadas() throws Exception {
        mvc.perform(get("/login"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Ingresar")));

        for (String ruta : List.of("/", "/productos", "/ventas", "/bodega", "/catalogo",
                "/movimientos", "/alertas", "/usuarios")) {
            mvc.perform(get(ruta))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("**/login"));
        }
    }

    @Test
    @DisplayName("El formulario de login incluye el token CSRF oculto")
    void loginIncluyeTokenCsrf() throws Exception {
        mvc.perform(get("/login"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("name=\"_csrf\"")));
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    @DisplayName("Un POST sin token CSRF devuelve 403 y con token se procesa")
    void csrfObligatorio() throws Exception {
        mvc.perform(post("/productos/nuevo")
                .param("sku", "CSRF-01")
                .param("name", "Producto CSRF")
                .param("category", "Frutos secos")
                .param("unit", "kg")
                .param("minimumStock", "0")
                .param("salePrice", "1000"))
            .andExpect(status().isForbidden());

        assertThat(products.findBySkuIgnoreCase("CSRF-01")).isEmpty();

        mvc.perform(post("/productos/nuevo")
                .with(csrf())
                .param("sku", "CSRF-01")
                .param("name", "Producto CSRF")
                .param("category", "Frutos secos")
                .param("unit", "kg")
                .param("minimumStock", "0")
                .param("salePrice", "1000"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrlPattern("/productos/*"));

        assertThat(products.findBySkuIgnoreCase("CSRF-01")).isPresent();
    }

    @Test
    @WithMockUser(username = "vendedor", roles = "VENTAS")
    @DisplayName("Ventas puede operar el día a día pero no entrar a administración")
    void vendedorNoAccedeAAdministracion() throws Exception {
        mvc.perform(get("/productos")).andExpect(status().isOk());
        mvc.perform(get("/ventas")).andExpect(status().isOk());
        mvc.perform(get("/ventas/nueva")).andExpect(status().isOk());

        for (String ruta : List.of("/usuarios", "/productos/nuevo", "/entradas/nueva",
                "/ubicaciones", "/proveedores")) {
            mvc.perform(get(ruta)).andExpect(status().isForbidden());
        }

        mvc.perform(post("/bodega/ajustar").with(csrf())
                .param("lotId", "1")
                .param("counted", "1")
                .param("reason", "prueba"))
            .andExpect(status().isForbidden());

        mvc.perform(post("/ventas/1/anular").with(csrf())
                .param("reason", "prueba"))
            .andExpect(status().isForbidden());

        mvc.perform(post("/entradas/nueva").with(csrf())).andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    @DisplayName("Administración accede a las rutas de gestión")
    void administradorAccedeAAdministracion() throws Exception {
        for (String ruta : List.of("/usuarios", "/productos/nuevo", "/entradas/nueva",
                "/ubicaciones", "/proveedores", "/bodega", "/alertas", "/mi-cuenta")) {
            mvc.perform(get(ruta)).andExpect(status().isOk());
        }
    }

    @Test
    @DisplayName("Cerrar sesión invalida la sesión y obliga a autenticarse de nuevo")
    void logoutInvalidaLaSesion() throws Exception {
        usuario("seg-admin", CLAVE_PRUEBA, "ADMIN", true);

        MvcResult login = mvc.perform(formLogin().user("seg-admin").password(CLAVE_PRUEBA))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/"))
            .andReturn();
        MockHttpSession session = (MockHttpSession) login.getRequest().getSession(false);
        assertThat(session).isNotNull();

        mvc.perform(get("/productos").session(session)).andExpect(status().isOk());

        mvc.perform(post("/logout").session(session).with(csrf()))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/login?logout"));

        assertThat(session.isInvalid()).isTrue();
        mvc.perform(get("/productos")).andExpect(status().is3xxRedirection());
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    @DisplayName("Las páginas privadas envían cabeceras de seguridad y no se cachean")
    void cabecerasDeSeguridad() throws Exception {
        mvc.perform(get("/productos"))
            .andExpect(status().isOk())
            .andExpect(header().string("X-Content-Type-Options", "nosniff"))
            // La tarea de seguridad cambió DENY por SAMEORIGIN a propósito (ver
            // docs/SEGURIDAD.md): la app se abre en el escritorio WebView2 y no se
            // embebe en sitios externos, pero sí puede mostrarse en su propio frame.
            .andExpect(header().string("X-Frame-Options", "SAMEORIGIN"))
            .andExpect(header().string("Content-Security-Policy",
                allOf(containsString("default-src 'self'"), containsString("frame-ancestors 'self'"))))
            .andExpect(header().string("Cache-Control", containsString("no-store")))
            .andExpect(header().string("Pragma", "no-cache"));
    }
}

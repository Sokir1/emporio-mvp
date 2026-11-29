package cl.emporio.web;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Flujo de autenticación por formulario contra cuentas reales de la base H2 de pruebas:
 * éxito, error de credenciales y cuenta deshabilitada.
 */
@DisplayName("Flujo de inicio de sesión")
class LoginFlowTest extends WebTestSupport {

    private static final String USUARIO_VENTAS = "ventas.login";
    private static final String USUARIO_ADMIN = "admin.login";
    private static final String USUARIO_DESHABILITADO = "deshabilitado.login";

    @BeforeEach
    void crearCuentas() {
        usuario(USUARIO_VENTAS, "Clave-Ventas-123", "VENTAS", true);
        usuario(USUARIO_ADMIN, "Clave-Admin-123", "ADMIN", true);
        usuario(USUARIO_DESHABILITADO, "Clave-Bloqueada-123", "VENTAS", false);
    }

    @Test
    @DisplayName("Credenciales correctas redirigen al resumen y dejan la sesión autenticada")
    void credencialesCorrectasRedirigenAlDashboard() throws Exception {
        MvcResult login = mvc.perform(formLogin().user(USUARIO_VENTAS).password("Clave-Ventas-123"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/"))
            .andReturn();

        MockHttpSession session = (MockHttpSession) login.getRequest().getSession(false);
        assertThat(session).isNotNull();

        mvc.perform(get("/").session(session))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Ventas de hoy")))
            .andExpect(content().string(containsString("Elige lo que necesitas hacer.")));
    }

    @Test
    @DisplayName("Un administrador también entra y ve las opciones de gestión")
    void administradorTambienIngresa() throws Exception {
        MvcResult login = mvc.perform(formLogin().user(USUARIO_ADMIN).password("Clave-Admin-123"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/"))
            .andReturn();

        MockHttpSession session = (MockHttpSession) login.getRequest().getSession(false);
        mvc.perform(get("/usuarios").session(session))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Equipo")));
    }

    @Test
    @DisplayName("Credenciales incorrectas vuelven a /login con el mensaje de error visible")
    void credencialesIncorrectasVuelvenConMensaje() throws Exception {
        mvc.perform(formLogin().user(USUARIO_VENTAS).password("clave-equivocada"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/login?error"));

        mvc.perform(get("/login?error"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("El usuario o la contraseña no son correctos.")))
            .andExpect(content().string(containsString("role=\"alert\"")));

        mvc.perform(get("/productos")).andExpect(status().is3xxRedirection());
    }

    @Test
    @DisplayName("Una cuenta deshabilitada no puede iniciar sesión")
    void cuentaDeshabilitadaNoIngresa() throws Exception {
        mvc.perform(formLogin().user(USUARIO_DESHABILITADO).password("Clave-Bloqueada-123"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/login?error"));

        mvc.perform(get("/productos"))
            .andExpect(status().is3xxRedirection());
    }

    @Test
    @DisplayName("El cierre de sesión exitoso muestra su confirmación en el login")
    void cierreDeSesionMuestraConfirmacion() throws Exception {
        mvc.perform(get("/login?logout"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Cerraste tu sesión.")));
    }
}

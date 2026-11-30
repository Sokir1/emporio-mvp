package cl.emporio.web;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Baja de una cuenta con la sesión abierta: el administrador deshabilita a la persona y
 * su sesión muere en el acto, sin esperar el timeout; la reactivación vuelve a permitir
 * el inicio de sesión. Usa logins reales contra la base H2 de pruebas.
 */
@DisplayName("Baja de usuario con sesión abierta")
class DeshabilitarUsuarioTest extends WebTestSupport {

    private static final String USUARIO_VENTAS = "ventas.baja";
    private static final String USUARIO_ADMIN = "admin.baja";

    @BeforeEach
    void crearCuentas() {
        usuario(USUARIO_VENTAS, "Clave-Ventas-123", "VENTAS", true);
        usuario(USUARIO_ADMIN, "Clave-Admin-123", "ADMIN", true);
    }

    private MockHttpSession login(String usuario, String clave) throws Exception {
        MvcResult resultado = mvc.perform(formLogin().user(usuario).password(clave))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/"))
            .andReturn();
        return (MockHttpSession) resultado.getRequest().getSession(false);
    }

    @Test
    @DisplayName("La sesión del dado de baja muere en el acto y la del administrador sigue viva")
    void laSesionDelDadoDeBajaMuereEnElActo() throws Exception {
        MockHttpSession sesionVentas = login(USUARIO_VENTAS, "Clave-Ventas-123");
        MockHttpSession sesionAdmin = login(USUARIO_ADMIN, "Clave-Admin-123");
        Long idVentas = users.findByUsernameIgnoreCase(USUARIO_VENTAS).orElseThrow().id;

        mvc.perform(post("/usuarios/" + idVentas + "/estado").session(sesionAdmin).with(csrf()))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/usuarios"));
        assertThat(users.findById(idVentas).orElseThrow().enabled).isFalse();

        // La próxima petición de la persona dada de baja ya no tiene sesión válida.
        mvc.perform(get("/").session(sesionVentas))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/login?expired"));
        mvc.perform(get("/").session(sesionAdmin))
            .andExpect(status().isOk());
    }

    @Test
    @DisplayName("Reactivar la cuenta vuelve a permitir el inicio de sesión")
    void reactivarVuelveAPermitirElLogin() throws Exception {
        MockHttpSession sesionAdmin = login(USUARIO_ADMIN, "Clave-Admin-123");
        Long idVentas = users.findByUsernameIgnoreCase(USUARIO_VENTAS).orElseThrow().id;

        mvc.perform(post("/usuarios/" + idVentas + "/estado").session(sesionAdmin).with(csrf()))
            .andExpect(status().is3xxRedirection());
        assertThat(users.findById(idVentas).orElseThrow().enabled).isFalse();

        mvc.perform(post("/usuarios/" + idVentas + "/estado").session(sesionAdmin).with(csrf()))
            .andExpect(status().is3xxRedirection());
        assertThat(users.findById(idVentas).orElseThrow().enabled).isTrue();

        login(USUARIO_VENTAS, "Clave-Ventas-123");
    }
}

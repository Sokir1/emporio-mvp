package cl.emporio.web;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Flujo de autenticación por formulario contra cuentas reales de la base H2 de pruebas:
 * éxito, error de credenciales y cuenta deshabilitada.
 *
 * <p>Esta clase usa un umbral de 5 fallos y una base propia para probar el bloqueo por
 * par usuario/IP sin que el umbral alto del resto de la suite lo impida.</p>
 */
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:emporio-login-bloqueo;MODE=MariaDB;DB_CLOSE_DELAY=-1",
    "emporio.security.login.max-intentos=5",
    "emporio.security.login.bloqueo=PT5M"
})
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

    // ---------------------------------------------------------------------------------
    // Bloqueo por par usuario/IP: una IP castigada no deja afuera al dueño
    // ---------------------------------------------------------------------------------

    @Test
    @DisplayName("Cinco fallos desde una IP no bloquean el login correcto desde otra")
    void fallosDesdeUnaIpNoBloqueanElLoginDesdeOtra() throws Exception {
        String cuenta = "login.ip.ajena";
        usuario(cuenta, CLAVE_PRUEBA, "VENTAS", true);
        for (int intento = 0; intento < 5; intento++) {
            mvc.perform(postComo(cuenta, "clave-equivocada", "10.0.0.9"))
                .andExpect(status().is3xxRedirection());
        }

        mvc.perform(postComo(cuenta, CLAVE_PRUEBA, "127.0.0.1"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/"));

        // El login correcto desde 127.0.0.1 no borra el bloqueo del par 10.0.0.9.
        mvc.perform(postComo(cuenta, CLAVE_PRUEBA, "10.0.0.9"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrlPattern("/login/bloqueado*"));
    }

    @Test
    @DisplayName("Tres pares bloqueados cierran la cuenta desde una cuarta IP")
    void tresIpsBloqueadasCierranLaCuenta() throws Exception {
        String cuenta = "login.tres.ips";
        usuario(cuenta, CLAVE_PRUEBA, "VENTAS", true);
        for (String ip : new String[] {"10.0.0.1", "10.0.0.2", "10.0.0.3"}) {
            for (int intento = 0; intento < 5; intento++) {
                mvc.perform(postComo(cuenta, "clave-equivocada", ip))
                    .andExpect(status().is3xxRedirection());
            }
        }

        mvc.perform(postComo(cuenta, CLAVE_PRUEBA, "10.0.0.4"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrlPattern("/login/bloqueado*"));
    }

    @Test
    @DisplayName("Dos pares bloqueados no cierran la cuenta desde una tercera IP")
    void dosIpsBloqueadasNoCierranLaCuenta() throws Exception {
        String cuenta = "login.dos.ips";
        usuario(cuenta, CLAVE_PRUEBA, "VENTAS", true);
        for (String ip : new String[] {"10.0.1.1", "10.0.1.2"}) {
            for (int intento = 0; intento < 5; intento++) {
                mvc.perform(postComo(cuenta, "clave-equivocada", ip))
                    .andExpect(status().is3xxRedirection());
            }
        }

        mvc.perform(postComo(cuenta, CLAVE_PRUEBA, "10.0.1.3"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/"));
    }

    @Test
    @DisplayName("Un POST bloqueado deja LOGIN_BLOQUEADO con el usuario y la IP en la auditoría")
    void bloqueoQuedaAuditadoParaUsuarioEIp() throws Exception {
        String cuenta = "login.bloqueo.auditado";
        String ip = "10.0.0.77";
        usuario(cuenta, CLAVE_PRUEBA, "VENTAS", true);
        for (int intento = 0; intento < 5; intento++) {
            mvc.perform(postComo(cuenta, "clave-equivocada", ip))
                .andExpect(status().is3xxRedirection());
        }

        // La auditoría es el logger AUDIT (no hay tabla): se engancha el appender
        // justo antes del intento bloqueado y se comprueba la línea emitida.
        Logger auditoria = (Logger) LoggerFactory.getLogger("AUDIT");
        ListAppender<ILoggingEvent> eventos = new ListAppender<>();
        eventos.start();
        auditoria.addAppender(eventos);
        try {
            mvc.perform(postComo(cuenta, CLAVE_PRUEBA, ip))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("/login/bloqueado*"));
        } finally {
            auditoria.detachAppender(eventos);
            eventos.stop();
        }

        assertThat(eventos.list)
            .anySatisfy(evento -> assertThat(evento.getFormattedMessage())
                .contains("evento=LOGIN_BLOQUEADO")
                .contains("usuario=\"" + cuenta + "\"")
                .contains("ip=\"" + ip + "\""));
    }

    /** POST de /login simulando el origen indicado, con CSRF como un navegador. */
    private static MockHttpServletRequestBuilder postComo(String usuario, String clave, String ip) {
        return post("/login").with(csrf())
            .with(peticion -> {
                peticion.setRemoteAddr(ip);
                return peticion;
            })
            .param("username", usuario)
            .param("password", clave);
    }
}

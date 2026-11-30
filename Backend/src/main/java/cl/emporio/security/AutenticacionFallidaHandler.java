package cl.emporio.security;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;

import java.io.IOException;

/**
 * Registra cada intento fallido, aplica el bloqueo temporal y muestra una página clara
 * cuando la cuenta quedó bloqueada. Los fallos normales vuelven a {@code /login?error}
 * para no romper el flujo existente del formulario.
 */
public class AutenticacionFallidaHandler implements AuthenticationFailureHandler {

    private final LoginAttemptService intentos;
    private final AuditoriaSeguridad auditoria;
    private final IdentificadorPeticion identificador;

    public AutenticacionFallidaHandler(LoginAttemptService intentos, AuditoriaSeguridad auditoria,
                                       IdentificadorPeticion identificador) {
        this.intentos = intentos;
        this.auditoria = auditoria;
        this.identificador = identificador;
    }

    @Override
    public void onAuthenticationFailure(HttpServletRequest request, HttpServletResponse response,
                                        AuthenticationException exception) throws IOException, ServletException {
        String usuario = request.getParameter("username");
        String ip = DireccionCliente.obtener(request);
        String requestId = identificador.obtener(request);

        // Spring Security lanza LockedException en sus comprobaciones previas. La segunda
        // condición cubre cualquier otro fallo mientras la cuenta sigue bloqueada: no se
        // vuelve a contar el intento ni se registra como credencial inválida.
        if (exception instanceof LockedException || intentos.estaBloqueadoUsuario(usuario)) {
            long minutos = intentos.minutosRestantes(usuario);
            auditoria.loginBloqueado(usuario, ip, requestId, minutos);
            redirigirBloqueo(request, response, minutos);
            return;
        }

        boolean bloqueado = intentos.fallo(usuario, ip);
        if (bloqueado) {
            // El intento también fue fallido: se registra antes del bloqueo para que el
            // conteo de LOGIN_FALLIDO coincida con los intentos reales.
            auditoria.loginFallido(usuario, ip, requestId, motivo(exception));
            long minutos = intentos.minutosRestantes(usuario);
            auditoria.bloqueo(usuario, ip, requestId, minutos);
            redirigirBloqueo(request, response, minutos);
            return;
        }

        auditoria.loginFallido(usuario, ip, requestId, motivo(exception));
        response.sendRedirect(request.getContextPath() + "/login?error");
    }

    /** Compartido con {@link LoginBloqueoFiltro} para no duplicar el destino del bloqueo. */
    static void redirigirBloqueo(HttpServletRequest request, HttpServletResponse response, long minutos)
            throws IOException {
        response.sendRedirect(request.getContextPath() + "/login/bloqueado?minutos=" + Math.max(1, minutos));
    }

    private static String motivo(AuthenticationException ex) {
        if (ex instanceof BadCredentialsException) return "credenciales inválidas";
        if (ex instanceof DisabledException) return "cuenta deshabilitada";
        return ex.getClass().getSimpleName();
    }
}

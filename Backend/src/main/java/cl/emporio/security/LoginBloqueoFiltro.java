package cl.emporio.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Corta un {@code POST /login} antes de que Spring Security valide las credenciales
 * cuando el par usuario/IP ya está bloqueado. Así un intento correcto desde una IP
 * castigada no llega a autenticar: se audita como {@code loginBloqueado} y se redirige a
 * {@code /login/bloqueado?minutos=N} con el mismo handler del formulario.
 *
 * <p>El bloqueo por cuenta (pares bloqueados de tres o más IPs) se sigue resolviendo en el
 * {@code UserDetailsService} con {@code accountLocked}, no en este filtro: aquí solo se
 * conoce la IP de la petición.</p>
 */
public class LoginBloqueoFiltro extends OncePerRequestFilter {

    private static final String RUTA_LOGIN = "/login";

    private final LoginAttemptService intentos;
    private final AuditoriaSeguridad auditoria;
    private final IdentificadorPeticion identificador;

    public LoginBloqueoFiltro(LoginAttemptService intentos, AuditoriaSeguridad auditoria,
                              IdentificadorPeticion identificador) {
        this.intentos = intentos;
        this.auditoria = auditoria;
        this.identificador = identificador;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (!esLogin(request)) {
            filterChain.doFilter(request, response);
            return;
        }
        String usuario = request.getParameter("username");
        String ip = DireccionCliente.obtener(request);
        if (!intentos.estaBloqueado(usuario, ip)) {
            filterChain.doFilter(request, response);
            return;
        }
        long minutos = Math.max(1, intentos.minutosRestantes(usuario, ip));
        auditoria.loginBloqueado(usuario, ip, identificador.obtener(request), minutos);
        AutenticacionFallidaHandler.redirigirBloqueo(request, response, minutos);
    }

    private static boolean esLogin(HttpServletRequest request) {
        if (!"POST".equalsIgnoreCase(request.getMethod())) return false;
        String ruta = request.getRequestURI();
        if (ruta == null) return false;
        String contexto = request.getContextPath();
        return ruta.equals(contexto + RUTA_LOGIN) || ruta.equals(RUTA_LOGIN);
    }
}

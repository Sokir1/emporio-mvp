package cl.emporio.api;

import cl.emporio.security.RespuestaJson;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;

import java.io.IOException;

/**
 * Entrada de autenticación para {@code /api/v1/**}: responde siempre JSON 401.
 *
 * <p>La API no debe redirigir a la página de login (un cliente HTTP recibiría un 302 con
 * HTML) ni depender de la cabecera {@code Accept}. La aplicación MVC conserva
 * {@code PuntoEntradaAutenticacion}, que sí redirige al navegador.</p>
 */
public class ApiAuthenticationEntryPoint implements AuthenticationEntryPoint {

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
                         AuthenticationException authException) throws IOException {
        RespuestaJson.escribir(response, HttpServletResponse.SC_UNAUTHORIZED, "no_autenticado",
            "Inicia sesión para continuar.");
    }

    /** Determina si la petición pertenece al prefijo versionado de la API. */
    public static boolean esRutaApi(HttpServletRequest request) {
        if (request == null) return false;
        String ruta = request.getRequestURI();
        if (ruta == null) return false;
        String contexto = request.getContextPath();
        if (contexto != null && !contexto.isEmpty() && ruta.startsWith(contexto)) {
            ruta = ruta.substring(contexto.length());
        }
        return ruta.equals("/api/v1") || ruta.startsWith("/api/v1/");
    }
}

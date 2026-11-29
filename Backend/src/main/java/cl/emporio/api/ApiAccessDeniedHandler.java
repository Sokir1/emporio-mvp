package cl.emporio.api;

import cl.emporio.security.AuditoriaSeguridad;
import cl.emporio.security.DireccionCliente;
import cl.emporio.security.IdentificadorPeticion;
import cl.emporio.security.RespuestaJson;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.access.AccessDeniedHandler;

import java.io.IOException;

/**
 * Respuesta de autorización denegada para {@code /api/v1/**}: JSON 403 con la misma
 * auditoría {@code ACCESO_DENEGADO} que usan las pantallas MVC.
 */
public class ApiAccessDeniedHandler implements AccessDeniedHandler {

    private final AuditoriaSeguridad auditoria;
    private final IdentificadorPeticion identificador;

    public ApiAccessDeniedHandler(AuditoriaSeguridad auditoria, IdentificadorPeticion identificador) {
        this.auditoria = auditoria;
        this.identificador = identificador;
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response,
                       AccessDeniedException accessDeniedException) throws IOException {
        auditoria.accesoDenegado(usuarioActual(), DireccionCliente.obtener(request),
            identificador.obtener(request), ruta(request));
        RespuestaJson.escribir(response, HttpServletResponse.SC_FORBIDDEN, "no_autorizado",
            "No tienes permiso para realizar esta acción.");
    }

    private static String usuarioActual() {
        Authentication autenticacion = SecurityContextHolder.getContext().getAuthentication();
        if (autenticacion == null || !autenticacion.isAuthenticated()
            || autenticacion instanceof AnonymousAuthenticationToken) {
            return "anónimo";
        }
        return autenticacion.getName();
    }

    private static String ruta(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String contexto = request.getContextPath();
        return contexto != null && !contexto.isEmpty() && uri.startsWith(contexto)
            ? uri.substring(contexto.length()) : uri;
    }
}

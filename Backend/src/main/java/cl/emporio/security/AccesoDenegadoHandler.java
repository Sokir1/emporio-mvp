package cl.emporio.security;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.access.AccessDeniedHandler;

import java.io.IOException;

/**
 * Respuesta a un acceso denegado: auditoría, 401 JSON para clientes que aceptan JSON y la
 * página propia 403 (con estado HTTP 403 real) para navegadores.
 */
public class AccesoDenegadoHandler implements AccessDeniedHandler {

    private final AuditoriaSeguridad auditoria;
    private final IdentificadorPeticion identificador;
    private final PaginaSeguridad pagina;

    public AccesoDenegadoHandler(AuditoriaSeguridad auditoria, IdentificadorPeticion identificador,
                                 PaginaSeguridad pagina) {
        this.auditoria = auditoria;
        this.identificador = identificador;
        this.pagina = pagina;
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response,
                       AccessDeniedException accessDeniedException) throws IOException, ServletException {
        String usuario = usuarioActual();
        String ip = DireccionCliente.obtener(request);
        String requestId = identificador.obtener(request);
        auditoria.accesoDenegado(usuario, ip, requestId, ruta(request));

        if (RespuestaJson.solicita(request)) {
            RespuestaJson.escribir(response, 401, "no_autorizado", "No tienes permiso para realizar esta acción.");
            return;
        }

        pagina.render(request, response, HttpServletResponse.SC_FORBIDDEN, "Acceso denegado",
            "No tienes permiso para abrir esta sección. Si necesitas hacerlo, pídeselo a quien administra el negocio.",
            null);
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
        return contexto != null && !contexto.isEmpty() && uri.startsWith(contexto) ? uri.substring(contexto.length()) : uri;
    }
}

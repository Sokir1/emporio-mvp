package cl.emporio.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Audita acciones sensibles que no pasan por un manejador de Spring Security: cambio de
 * contraseña propia y creación de usuarios desde el módulo de personal. Se engancha en
 * {@code afterCompletion} para no modificar los controladores existentes y solo registra
 * respuestas exitosas (redirección posterior a un POST), de modo que un formulario con
 * errores de validación no se confunda con una operación realizada.
 */
@Component
public class AuditoriaWebInterceptor implements HandlerInterceptor {

    private final AuditoriaSeguridad auditoria;
    private final IdentificadorPeticion identificador;

    public AuditoriaWebInterceptor(AuditoriaSeguridad auditoria, IdentificadorPeticion identificador) {
        this.auditoria = auditoria;
        this.identificador = identificador;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        if (ex != null) return;
        int estado = response.getStatus();
        if (estado < 300 || estado >= 400) return;
        if (!"POST".equalsIgnoreCase(request.getMethod())) return;

        String ruta = ruta(request);
        String ip = DireccionCliente.obtener(request);
        String requestId = identificador.obtener(request);
        if ("/mi-cuenta/clave".equals(ruta)) {
            auditoria.cambioPassword(actor(), ip, requestId);
        } else if ("/usuarios".equals(ruta)) {
            auditoria.usuarioCreado(actor(), request.getParameter("username"), request.getParameter("role"), ip, requestId);
        }
    }

    private static String actor() {
        Authentication autenticacion = SecurityContextHolder.getContext().getAuthentication();
        return autenticacion == null || !autenticacion.isAuthenticated() ? "desconocido" : autenticacion.getName();
    }

    private static String ruta(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String contexto = request.getContextPath();
        return contexto != null && !contexto.isEmpty() && uri.startsWith(contexto) ? uri.substring(contexto.length()) : uri;
    }
}

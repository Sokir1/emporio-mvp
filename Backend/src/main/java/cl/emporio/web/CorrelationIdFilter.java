package cl.emporio.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Asigna un identificador de correlación a cada petición.
 *
 * <p>Se ejecuta antes que Spring Security para que absolutamente todas las
 * peticiones (incluidas las rechazadas con 401/403) tengan requestId y lo
 * devuelvan en la cabecera de respuesta. El MDC se limpia siempre en
 * {@code finally}: los hilos de Tomcat se reutilizan y una fuga haría que una
 * petición heredara el identificador de otra.</p>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationIdFilter extends OncePerRequestFilter {

    public static final String CABECERA_REQUEST_ID = "X-Request-Id";
    public static final String ATRIBUTO_REQUEST_ID = CorrelationIdFilter.class.getName() + ".requestId";
    public static final String MDC_REQUEST_ID = "requestId";

    /** Acepta exactamente el formato documentado: 8 a 64 caracteres seguros para logs. */
    private static final Pattern FORMATO_VALIDO = Pattern.compile("[A-Za-z0-9_-]{8,64}");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String requestId = request.getHeader(CABECERA_REQUEST_ID);
        if (requestId == null || !FORMATO_VALIDO.matcher(requestId).matches()) {
            requestId = UUID.randomUUID().toString().replace("-", "");
        }

        request.setAttribute(ATRIBUTO_REQUEST_ID, requestId);
        MDC.put(MDC_REQUEST_ID, requestId);
        // La cabecera se escribe antes de la cadena: también aparece en 401, 403 o 500.
        response.setHeader(CABECERA_REQUEST_ID, requestId);
        try {
            ponerUsuarioEnMdc();
            chain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_REQUEST_ID);
            // Por si un filtro posterior no alcanzó a limpiarlo (p. ej. una excepción).
            MDC.remove(UsuarioMdcFilter.MDC_USUARIO);
        }
    }

    /**
     * Spring Security todavía no se ejecutó en este punto (este filtro va primero),
     * así que normalmente no hay autenticación. Se deja preparado para servlets de
     * error o reenvíos donde el contexto ya exista. El caso normal lo cubre
     * {@link UsuarioMdcFilter}, que corre después de la cadena de seguridad.
     */
    private void ponerUsuarioEnMdc() {
        Authentication autenticacion = SecurityContextHolder.getContext().getAuthentication();
        if (autenticacion != null
                && autenticacion.isAuthenticated()
                && !(autenticacion instanceof AnonymousAuthenticationToken)) {
            MDC.put(UsuarioMdcFilter.MDC_USUARIO, autenticacion.getName());
        }
    }
}

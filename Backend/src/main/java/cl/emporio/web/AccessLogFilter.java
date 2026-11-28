package cl.emporio.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Registra una única línea por petición con método, ruta, status, duración,
 * requestId y usuario.
 *
 * <p>Se ejecuta antes de Spring Security para poder registrar también los
 * rechazos (302 al login, 401, 403). El usuario lo deja {@link UsuarioMdcFilter}
 * en un atributo de la petición cuando la cadena de seguridad lo autenticó.</p>
 *
 * <p>Nunca registra query string, cuerpos ni parámetros: ahí pueden viajar
 * contraseñas o datos personales.</p>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class AccessLogFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger("emporio.acceso");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long inicio = System.nanoTime();
        try {
            chain.doFilter(request, response);
        } finally {
            long duracionMs = (System.nanoTime() - inicio) / 1_000_000L;
            int status = response.getStatus();
            String requestId = (String) request.getAttribute(CorrelationIdFilter.ATRIBUTO_REQUEST_ID);
            String usuario = (String) request.getAttribute(UsuarioMdcFilter.ATRIBUTO_USUARIO);
            String requestIdLog = requestId == null ? "-" : requestId;
            String usuarioLog = usuario == null ? "-" : usuario;

            // El MDC del filtro de usuario ya se limpió: se repone solo para esta línea.
            if (usuario != null) {
                MDC.put(UsuarioMdcFilter.MDC_USUARIO, usuario);
            }
            try {
                if (status >= 500) {
                    log.warn("metodo={} ruta={} status={} duracion_ms={} requestId={} usuario={}",
                            request.getMethod(), request.getRequestURI(), status, duracionMs,
                            requestIdLog, usuarioLog);
                } else if (status >= 400) {
                    log.info("metodo={} ruta={} status={} duracion_ms={} requestId={} usuario={}",
                            request.getMethod(), request.getRequestURI(), status, duracionMs,
                            requestIdLog, usuarioLog);
                } else {
                    log.debug("metodo={} ruta={} status={} duracion_ms={} requestId={} usuario={}",
                            request.getMethod(), request.getRequestURI(), status, duracionMs,
                            requestIdLog, usuarioLog);
                }
            } finally {
                if (usuario != null) {
                    MDC.remove(UsuarioMdcFilter.MDC_USUARIO);
                }
            }
        }
    }
}

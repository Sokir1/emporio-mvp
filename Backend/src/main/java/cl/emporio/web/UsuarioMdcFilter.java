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

/**
 * Publica el usuario autenticado en el MDC ({@code usuario}) y en un atributo
 * de la petición para que el access log pueda incluirlo.
 *
 * <p>Corre después de la cadena de Spring Security (orden 0; Security usa -100),
 * que es el primer momento en el que el {@code Authentication} está disponible.
 * El atributo de petición sobrevive a la limpieza del MDC y lo consume
 * {@link AccessLogFilter} al terminar la petición.</p>
 */
@Component
@Order(0)
public class UsuarioMdcFilter extends OncePerRequestFilter {

    public static final String MDC_USUARIO = "usuario";
    public static final String ATRIBUTO_USUARIO = UsuarioMdcFilter.class.getName() + ".usuario";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String usuario = usuarioAutenticado();
        if (usuario != null) {
            MDC.put(MDC_USUARIO, usuario);
            request.setAttribute(ATRIBUTO_USUARIO, usuario);
        }
        try {
            chain.doFilter(request, response);
        } finally {
            if (usuario != null) {
                MDC.remove(MDC_USUARIO);
            }
        }
    }

    private String usuarioAutenticado() {
        Authentication autenticacion = SecurityContextHolder.getContext().getAuthentication();
        if (autenticacion == null
                || !autenticacion.isAuthenticated()
                || autenticacion instanceof AnonymousAuthenticationToken) {
            return null;
        }
        return autenticacion.getName();
    }
}

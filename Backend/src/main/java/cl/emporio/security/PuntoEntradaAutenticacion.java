package cl.emporio.security;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;

import java.io.IOException;

/**
 * Punto de entrada de autenticación: para navegadores redirige a /login (comportamiento
 * actual); para clientes que piden JSON responde 401 sin HTML, de modo que el JavaScript
 * pueda distinguir una sesión vencida de un error de permisos.
 */
public class PuntoEntradaAutenticacion extends LoginUrlAuthenticationEntryPoint {

    public PuntoEntradaAutenticacion() {
        super("/login");
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
                         AuthenticationException authException) throws IOException, ServletException {
        if (RespuestaJson.solicita(request)) {
            RespuestaJson.escribir(response, 401, "no_autenticado", "Inicia sesión para continuar.");
            return;
        }
        super.commence(request, response, authException);
    }
}

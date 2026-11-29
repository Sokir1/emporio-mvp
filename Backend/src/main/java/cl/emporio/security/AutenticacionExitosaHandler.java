package cl.emporio.security;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationSuccessHandler;

import java.io.IOException;

/** Limpia el contador de intentos y audita el ingreso correcto. */
public class AutenticacionExitosaHandler extends SimpleUrlAuthenticationSuccessHandler {

    private final LoginAttemptService intentos;
    private final AuditoriaSeguridad auditoria;
    private final IdentificadorPeticion identificador;

    public AutenticacionExitosaHandler(LoginAttemptService intentos, AuditoriaSeguridad auditoria,
                                       IdentificadorPeticion identificador) {
        super("/");
        this.intentos = intentos;
        this.auditoria = auditoria;
        this.identificador = identificador;
        setAlwaysUseDefaultTargetUrl(true);
    }

    @Override
    public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response,
                                        Authentication authentication) throws IOException, ServletException {
        String ip = DireccionCliente.obtener(request);
        intentos.exito(authentication.getName(), ip);
        auditoria.loginExitoso(authentication.getName(), ip, identificador.obtener(request));
        super.onAuthenticationSuccess(request, response, authentication);
    }
}

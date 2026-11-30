package cl.emporio.security;

import org.springframework.security.core.session.SessionInformation;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Component;

/**
 * Expira en el acto las sesiones HTTP de una cuenta por su nombre de usuario.
 *
 * <p>Se usa al dar de baja a una persona: su sesión abierta no debe sobrevivir hasta
 * el timeout de 30 minutos. La comparación es por {@link UserDetails#getUsername()}
 * y no por identidad del principal, porque cada inicio de sesión crea un objeto nuevo.</p>
 */
@Component
public class SesionesUsuario {

    private final SessionRegistry registro;

    public SesionesUsuario(SessionRegistry registro) {
        this.registro = registro;
    }

    /** Marca como vencidas todas las sesiones del usuario; sin sesiones abiertas es no-op. */
    public void expirar(String username) {
        for (Object principal : registro.getAllPrincipals()) {
            if (principal instanceof UserDetails detalles && detalles.getUsername().equalsIgnoreCase(username)) {
                for (SessionInformation sesion : registro.getAllSessions(principal, false)) {
                    sesion.expireNow();
                }
            }
        }
    }
}

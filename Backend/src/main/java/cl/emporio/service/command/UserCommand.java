package cl.emporio.service.command;

/** Alta de una cuenta del equipo con su rol. */
public record UserCommand(String username, String displayName, String password, String role) {
}

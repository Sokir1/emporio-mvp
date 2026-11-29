package cl.emporio.service.command;

/** Cambio de contraseña de la propia cuenta, con actual y confirmación. */
public record PasswordChangeCommand(String username, String currentPassword, String newPassword, String confirmation) {
}

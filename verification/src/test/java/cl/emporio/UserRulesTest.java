package cl.emporio;

import cl.emporio.model.AppUser;
import cl.emporio.service.BusinessException;
import cl.emporio.service.command.PasswordChangeCommand;
import cl.emporio.service.command.UserCommand;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Reglas de usuario y contraseña")
class UserRulesTest extends DomainTestSupport {

    private static final String CLAVE_INICIAL = "Clave-Inicial-123";

    private UserCommand usuario(String username, String password) {
        return usuario(username, password, "VENTAS");
    }

    private UserCommand usuario(String username, String password, String role) {
        return new UserCommand(username, "Usuario " + username, password, role);
    }

    private static PasswordChangeCommand cambio(String username, String actual, String nueva, String confirmacion) {
        return new PasswordChangeCommand(username, actual, nueva, confirmacion);
    }

    @Test
    @DisplayName("La contraseña de menos de 10 caracteres se rechaza")
    void contrasenaCortaSeRechaza() {
        assertThatThrownBy(() -> inventory.createUser(usuario("corto", "Corta-1")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("al menos 10 caracteres");
        assertThat(users.findByUsernameIgnoreCase("corto")).isEmpty();
    }

    @Test
    @DisplayName("La contraseña de más de 72 bytes se rechaza aunque tenga pocos caracteres")
    void contrasenaDeMasDe72BytesSeRechaza() {
        String larga = "ñ".repeat(40);

        assertThat(larga.length()).isLessThan(72);
        assertThat(larga.getBytes(StandardCharsets.UTF_8).length).isGreaterThan(72);
        assertThatThrownBy(() -> inventory.createUser(usuario("bytes", larga)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("72 bytes");
        assertThat(users.findByUsernameIgnoreCase("bytes")).isEmpty();
    }

    @Test
    @DisplayName("El usuario duplicado se rechaza sin distinguir mayúsculas")
    void usuarioDuplicadoSeRechaza() {
        inventory.createUser(usuario("vendedor.prueba", CLAVE_INICIAL));

        assertThatThrownBy(() -> inventory.createUser(usuario("VENDEDOR.PRUEBA", "Otra-Clave-456")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("ya existe");
        assertThat(users.findAll().stream().filter(u -> "vendedor.prueba".equals(u.username))).hasSize(1);
    }

    @Test
    @DisplayName("El rol fuera de ADMIN/VENTAS se rechaza")
    void rolInvalidoSeRechaza() {
        assertThatThrownBy(() -> inventory.createUser(usuario("jefe", CLAVE_INICIAL, "GERENTE")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Rol no válido");
        assertThat(users.findByUsernameIgnoreCase("jefe")).isEmpty();
    }

    @Test
    @DisplayName("Cambiar la contraseña exige que la actual sea correcta")
    void cambioConActualIncorrectaFalla() {
        inventory.createUser(usuario("cuenta.actual", CLAVE_INICIAL));
        String hashAntes = users.findByUsernameIgnoreCase("cuenta.actual").orElseThrow().passwordHash;

        assertThatThrownBy(() -> inventory.changePassword(cambio("cuenta.actual", "No-Es-La-Clave-9",
                "Nueva-Clave-456", "Nueva-Clave-456")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("actual no es correcta");
        assertThat(users.findByUsernameIgnoreCase("cuenta.actual").orElseThrow().passwordHash).isEqualTo(hashAntes);
    }

    @Test
    @DisplayName("La nueva contraseña no puede ser igual a la anterior")
    void nuevaContrasenaIgualALaAnteriorFalla() {
        inventory.createUser(usuario("cuenta.igual", CLAVE_INICIAL));

        assertThatThrownBy(() -> inventory.changePassword(cambio("cuenta.igual", CLAVE_INICIAL,
                CLAVE_INICIAL, CLAVE_INICIAL)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("diferente de la actual");
    }

    @Test
    @DisplayName("La confirmación de la nueva contraseña debe coincidir")
    void confirmacionDistintaFalla() {
        inventory.createUser(usuario("cuenta.confirma", CLAVE_INICIAL));

        assertThatThrownBy(() -> inventory.changePassword(cambio("cuenta.confirma", CLAVE_INICIAL,
                "Nueva-Clave-456", "Nueva-Clave-457")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("no coinciden");
    }

    @Test
    @DisplayName("Un cambio válido reemplaza el hash y deja vigente la nueva contraseña")
    void cambioValidoReemplazaElHash() {
        inventory.createUser(usuario("cuenta.valida", CLAVE_INICIAL));
        String hashAntes = users.findByUsernameIgnoreCase("cuenta.valida").orElseThrow().passwordHash;

        inventory.changePassword(cambio("cuenta.valida", CLAVE_INICIAL, "Nueva-Clave-456", "Nueva-Clave-456"));

        AppUser actualizado = users.findByUsernameIgnoreCase("cuenta.valida").orElseThrow();
        assertThat(actualizado.passwordHash).isNotEqualTo(hashAntes);
        assertThat(passwords.matches(CLAVE_INICIAL, actualizado.passwordHash)).isFalse();
        assertThat(passwords.matches("Nueva-Clave-456", actualizado.passwordHash)).isTrue();
    }
}

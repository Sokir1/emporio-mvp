package cl.emporio.config;

import cl.emporio.controller.Forms;
import cl.emporio.repository.UserRepository;
import cl.emporio.security.AuditoriaSeguridad;
import cl.emporio.service.InventoryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * Crea el administrador inicial a partir de las variables de entorno del primer arranque.
 *
 * <p>Reglas de seguridad:</p>
 * <ul>
 *   <li>solo actúa si la tabla de usuarios está vacía; nunca recrea ni sobrescribe una
 *       cuenta existente (verificado: {@code users.count() > 0} retorna sin escribir);</li>
 *   <li>exige {@code ADMIN_PASSWORD} de al menos 12 caracteres y hasta 72 bytes (límite de
 *       BCrypt); si falta, la aplicación no arranca con un administrador sin contraseña;</li>
 *   <li>registra la creación sin incluir la contraseña ni su hash y recuerda cambiarla en
 *       el primer ingreso.</li>
 * </ul>
 */
@Component
public class Bootstrap implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(Bootstrap.class);

    /** Mínimo para la contraseña inicial del administrador (el resto de usuarios usa 10). */
    static final int LONGITUD_MINIMA_ADMIN = 12;

    /** Límite técnico de BCrypt; más bytes se truncan y permitirían contraseñas ambiguas. */
    static final int BYTES_MAXIMOS_BCRYPT = 72;

    private final UserRepository users;
    private final InventoryService inventory;
    private final AuditoriaSeguridad auditoria;
    private final String username;
    private final String password;

    public Bootstrap(UserRepository users, InventoryService inventory, AuditoriaSeguridad auditoria,
                     @Value("${emporio.admin.username:admin}") String username,
                     @Value("${emporio.admin.password:}") String password) {
        this.users = users;
        this.inventory = inventory;
        this.auditoria = auditoria;
        this.username = username;
        this.password = password;
    }

    @Override
    public void run(String... args) {
        if (users.count() > 0) {
            // Ya existe al menos una cuenta: no se recrea ni se sobrescribe el admin.
            // Si se rota la contraseña, se hace desde "Mi cuenta" o con una tarea explícita.
            return;
        }

        validarCredencialesIniciales();

        Forms.UserForm form = new Forms.UserForm();
        form.username = username;
        form.displayName = "Administración";
        form.password = password;
        form.role = "ADMIN";
        inventory.createUser(form);

        log.warn("Se creó la cuenta de administrador '{}' con ADMIN_PASSWORD. La contraseña no se registra en los logs; cámbiala en el primer inicio de sesión (Mi cuenta).", username);
        auditoria.usuarioCreado("bootstrap", username, "ADMIN", "local", null);
    }

    private void validarCredencialesIniciales() {
        if (username == null || username.isBlank()) {
            throw new IllegalStateException(
                "Falta ADMIN_USERNAME: define el nombre de usuario del administrador inicial (por defecto 'admin').");
        }
        if (password == null || password.isBlank()) {
            throw new IllegalStateException(
                "Falta ADMIN_PASSWORD: define una contraseña de al menos " + LONGITUD_MINIMA_ADMIN
                    + " caracteres para crear el administrador inicial.");
        }
        if (password.length() < LONGITUD_MINIMA_ADMIN) {
            throw new IllegalStateException(
                "ADMIN_PASSWORD es demasiado corta: debe tener al menos " + LONGITUD_MINIMA_ADMIN + " caracteres.");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > BYTES_MAXIMOS_BCRYPT) {
            throw new IllegalStateException(
                "ADMIN_PASSWORD supera los " + BYTES_MAXIMOS_BCRYPT + " bytes admitidos por BCrypt.");
        }
        if (!username.trim().matches("[a-zA-Z0-9._-]{1,80}")) {
            throw new IllegalStateException(
                "ADMIN_USERNAME no es válido: solo se permiten letras, números, punto, guion y guion bajo (máximo 80).");
        }
    }
}

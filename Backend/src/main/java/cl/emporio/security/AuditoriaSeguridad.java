package cl.emporio.security;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * Registro de eventos de seguridad en una línea de texto con formato estable.
 *
 * <p>Cada evento se escribe con el logger dedicado {@code AUDIT} y el patrón:</p>
 *
 * <pre>
 * ts=&lt;ISO-8601&gt; evento=&lt;LOGIN_OK|LOGIN_FALLIDO|...&gt; usuario="..." actor="..." ip="..." resultado=... intento=... detalle="..."
 * </pre>
 *
 * <p>El formato es intencionalmente plano (clave=valor separados por espacios y valores
 * entre comillas) para que cualquier colector de logs lo pueda parsear sin dependencias.
 * Nunca se registra una contraseña, un hash ni un token: solo el nombre de usuario, la
 * IP de origen, el resultado y un detalle acotado.</p>
 *
 * <p>Además del log, {@link #bloqueo(String, String, String, long)} incrementa el
 * contador {@value #BLOQUEOS_LOGIN} para que Prometheus y Grafana puedan graficar los
 * bloqueos temporales sin parsear texto. Se cuenta solo el bloqueo nuevo: los
 * reintentos mientras la cuenta sigue bloqueada los registra
 * {@link #loginBloqueado(String, String, String, long)} y no vuelven a incrementar.</p>
 */
@Component
public class AuditoriaSeguridad {

    /** Nombre Micrometer; en Prometheus queda como {@code emporio_seguridad_bloqueos_login_total}. */
    public static final String BLOQUEOS_LOGIN = "emporio.seguridad.bloqueos_login";

    /** Logger dedicado para que la configuración de logging pueda enrutar AUDIT aparte. */
    private static final Logger AUDIT = LoggerFactory.getLogger("AUDIT");

    private static final int MAX_DETALLE = 160;

    private final Counter bloqueosLogin;

    public AuditoriaSeguridad(MeterRegistry registry) {
        this.bloqueosLogin = Counter.builder(BLOQUEOS_LOGIN)
            .description("Bloqueos temporales de inicio de sesión por intentos fallidos")
            .register(registry);
    }

    public void loginExitoso(String usuario, String ip, String requestId) {
        registrar("LOGIN_OK", usuario, "-", ip, "EXITO", requestId, "inicio de sesión correcto");
    }

    public void loginFallido(String usuario, String ip, String requestId, String motivo) {
        registrar("LOGIN_FALLIDO", usuario, "-", ip, "FALLO", requestId, motivo);
    }

    public void loginBloqueado(String usuario, String ip, String requestId, long minutosRestantes) {
        registrar("LOGIN_BLOQUEADO", usuario, "-", ip, "BLOQUEADO", requestId,
            "intento con la cuenta bloqueada; minutos restantes=" + minutosRestantes);
    }

    public void bloqueo(String usuario, String ip, String requestId, long minutosRestantes) {
        bloqueosLogin.increment();
        registrar("BLOQUEO", usuario, "-", ip, "BLOQUEADO", requestId,
            "límite de intentos fallidos alcanzado; minutos restantes=" + minutosRestantes);
    }

    public void logout(String usuario, String ip, String requestId) {
        registrar("LOGOUT", usuario, "-", ip, "EXITO", requestId, "sesión cerrada");
    }

    public void cambioPassword(String usuario, String ip, String requestId) {
        registrar("CAMBIO_CLAVE", usuario, usuario, ip, "EXITO", requestId, "contraseña actualizada por el propio usuario");
    }

    public void usuarioCreado(String actor, String usuario, String rol, String ip, String requestId) {
        registrar("USUARIO_CREADO", usuario, actor, ip, "EXITO", requestId, "rol=" + valor(rol));
    }

    public void accesoDenegado(String usuario, String ip, String requestId, String ruta) {
        registrar("ACCESO_DENEGADO", usuario, "-", ip, "DENEGADO", requestId, "ruta=" + valor(ruta));
    }

    private void registrar(String evento, String usuario, String actor, String ip, String resultado,
                           String requestId, String detalle) {
        AUDIT.info("ts={} evento={} usuario=\"{}\" actor=\"{}\" ip=\"{}\" resultado={} requestId=\"{}\" detalle=\"{}\"",
            Instant.now().toString(),
            evento,
            limpiar(usuario),
            limpiar(actor),
            limpiar(ip),
            resultado,
            limpiar(requestId),
            recortar(limpiar(detalle)));
    }

    /** Quita saltos de línea y comillas para que un valor no pueda inyectar campos falsos. */
    static String limpiar(String valor) {
        if (valor == null || valor.isBlank()) return "-";
        String limpio = valor.replaceAll("[\\r\\n\\t\\u0000-\\u001F\\u007F]", " ")
            .replace('"', '\'')
            .replace('\\', '/')
            .trim();
        return limpio.isBlank() ? "-" : limpio;
    }

    private static String recortar(String valor) {
        return valor.length() > MAX_DETALLE ? valor.substring(0, MAX_DETALLE) : valor;
    }

    private static String valor(String texto) {
        return texto == null || texto.isBlank() ? "-" : texto.trim();
    }
}

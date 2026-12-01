package cl.emporio.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Limitador de intentos de inicio de sesión, sin dependencias externas.
 *
 * <p>Los intentos se agrupan por {@code usuario + IP} en un {@link ConcurrentHashMap} con
 * ventana deslizante (por defecto 15 minutos). Al alcanzar el máximo (por defecto 5) el
 * par usuario/IP queda bloqueado (por defecto 15 minutos) y un login correcto limpia solo
 * ese par. La cuenta se considera bloqueada ({@link #estaBloqueadoUsuario(String)}) cuando
 * hay pares bloqueados de al menos tres IPs distintas: una o dos IPs bloqueadas no dejan
 * afuera al dueño desde otro origen, pero un patrón distribuido sí cierra la cuenta.
 * (Un atacante con muchas IPs todavía podría forzar el bloqueo de la cuenta; el borde es
 * la contención principal.) Esa decisión es razonable para una aplicación local/LAN de
 * usuarios conocidos.</p>
 *
 * <p>La limpieza es periódica ({@link #limpiarExpirados()}) y también hay un tope duro de
 * registros para que un flujo de usuarios inexistentes no haga crecer el mapa sin límite.</p>
 */
@Component
public final class LoginAttemptService {

    private static final Logger log = LoggerFactory.getLogger(LoginAttemptService.class);

    private static final String SEPARADOR = "\u0000";
    private static final int MAX_REGISTROS = 10_000;
    private static final int MAX_IP = 64;
    /** Pares usuario/IP bloqueados que hacen falta para cerrar la cuenta entera. */
    private static final int IPS_PARA_BLOQUEO_USUARIO = 3;

    private final int maxIntentos;
    private final Duration ventana;
    private final Duration bloqueo;
    private final Clock reloj;
    private final Map<String, Intentos> registros = new ConcurrentHashMap<>();

    public LoginAttemptService(
            @Value("${emporio.security.login.max-intentos:5}") int maxIntentos,
            @Value("${emporio.security.login.ventana:PT15M}") Duration ventana,
            @Value("${emporio.security.login.bloqueo:PT15M}") Duration bloqueo) {
        if (maxIntentos < 1) throw new IllegalStateException("emporio.security.login.max-intentos debe ser mayor que 0");
        if (ventana == null || ventana.isZero() || ventana.isNegative())
            throw new IllegalStateException("emporio.security.login.ventana debe ser una duración positiva (ISO-8601, por ejemplo PT15M)");
        if (bloqueo == null || bloqueo.isZero() || bloqueo.isNegative())
            throw new IllegalStateException("emporio.security.login.bloqueo debe ser una duración positiva (ISO-8601, por ejemplo PT15M)");
        this.maxIntentos = maxIntentos;
        this.ventana = ventana;
        this.bloqueo = bloqueo;
        this.reloj = Clock.systemUTC();
    }

    /**
     * Registra un intento fallido.
     *
     * @return {@code true} si el intento dejó la cuenta bloqueada (o ya lo estaba).
     */
    public boolean fallo(String usuario, String ip) {
        String clave = clave(usuario, ip);
        recortarSiHaceFalta(clave);
        boolean[] bloqueado = new boolean[1];
        registros.compute(clave, (k, actual) -> {
            Intentos intentos = actual != null ? actual : new Intentos();
            bloqueado[0] = intentos.fallar(reloj.instant(), maxIntentos, ventana, bloqueo);
            return intentos;
        });
        if (bloqueado[0]) log.warn("Se bloqueó temporalmente el acceso para el usuario '{}' ({} intentos fallidos)",
            AuditoriaSeguridad.limpiar(usuario), maxIntentos);
        return bloqueado[0];
    }

    /**
     * Limpia los intentos fallidos del par usuario/IP que acertó. Los bloqueos de otras
     * IPs se conservan: cambiar de origen no borra el bloqueo del atacante.
     */
    public void exito(String usuario, String ip) {
        registros.remove(clave(usuario, ip));
    }

    /** Indica si el par usuario/IP está bloqueado en este momento. */
    public boolean estaBloqueado(String usuario, String ip) {
        Intentos intentos = registros.get(clave(usuario, ip));
        return intentos != null && intentos.estaBloqueado(reloj.instant(), ventana, bloqueo);
    }

    /**
     * Indica si el usuario está bloqueado desde al menos tres IPs distintas. Es la
     * comprobación que usa el {@code UserDetailsService}: un par bloqueado (o dos) no
     * impide un login correcto desde otro origen, pero un bloqueo distribuido sí cierra
     * la cuenta para cualquier IP.
     */
    public boolean estaBloqueadoUsuario(String usuario) {
        String prefijo = normalizar(usuario) + SEPARADOR;
        Instant ahora = reloj.instant();
        Set<String> ipsBloqueadas = new HashSet<>(IPS_PARA_BLOQUEO_USUARIO);
        for (Map.Entry<String, Intentos> entrada : registros.entrySet()) {
            String clave = entrada.getKey();
            if (!clave.startsWith(prefijo) || !entrada.getValue().estaBloqueado(ahora, ventana, bloqueo)) {
                continue;
            }
            ipsBloqueadas.add(clave.substring(prefijo.length()));
            if (ipsBloqueadas.size() >= IPS_PARA_BLOQUEO_USUARIO) return true;
        }
        return false;
    }

    /** Minutos que faltan para que un par usuario/IP pueda volver a intentar (mínimo 1). */
    public long minutosRestantes(String usuario, String ip) {
        Intentos intentos = registros.get(clave(usuario, ip));
        long segundos = intentos == null ? 0 : intentos.segundosRestantes(reloj.instant());
        return Math.max(1, (segundos + 59) / 60);
    }

    /** Minutos que faltan para que el usuario pueda volver a intentar (mínimo 1). */
    public long minutosRestantes(String usuario) {
        String prefijo = normalizar(usuario) + SEPARADOR;
        Instant ahora = reloj.instant();
        long mayor = 0;
        for (Map.Entry<String, Intentos> entrada : registros.entrySet()) {
            if (entrada.getKey().startsWith(prefijo)) {
                mayor = Math.max(mayor, entrada.getValue().segundosRestantes(ahora));
            }
        }
        return Math.max(1, (mayor + 59) / 60);
    }

    /** Limpieza periódica: elimina registros sin intentos vigentes ni bloqueo activo. */
    @Scheduled(fixedDelayString = "${emporio.security.login.limpieza-ms:300000}", initialDelayString = "${emporio.security.login.limpieza-ms:300000}")
    public void limpiarExpirados() {
        Instant ahora = reloj.instant();
        int antes = registros.size();
        registros.entrySet().removeIf(entrada -> !entrada.getValue().esVigente(ahora, ventana, bloqueo));
        int eliminados = antes - registros.size();
        if (eliminados > 0) log.debug("Limpieza de intentos de login: {} registro(s) eliminado(s), {} vigente(s)", eliminados, registros.size());
    }

    private void recortarSiHaceFalta(String clave) {
        if (registros.size() < MAX_REGISTROS || registros.containsKey(clave)) return;
        limpiarExpirados();
        if (registros.size() >= MAX_REGISTROS) {
            // Tope duro: ante un flujo anómalo se descarta un registro arbitrario. Los
            // registros vigentes son acotados por la ventana y la limpieza periódica.
            registros.keySet().stream().findFirst().ifPresent(registros::remove);
            log.warn("El mapa de intentos de login alcanzó el tope de {} registros; se descartó el más antiguo disponible", MAX_REGISTROS);
        }
    }

    private static String clave(String usuario, String ip) {
        return normalizar(usuario) + SEPARADOR + normalizarIp(ip);
    }

    private static String normalizar(String usuario) {
        if (usuario == null) return "";
        return usuario.replace(SEPARADOR, "").trim().toLowerCase(Locale.ROOT);
    }

    private static String normalizarIp(String ip) {
        if (ip == null || ip.isBlank()) return "desconocida";
        String limpia = ip.replace(SEPARADOR, "").trim();
        if (limpia.isBlank()) return "desconocida";
        return limpia.length() > MAX_IP ? limpia.substring(0, MAX_IP) : limpia;
    }

    /** Estado mutable de un par usuario/IP, siempre accedido bajo su propio monitor. */
    private static final class Intentos {
        private final ArrayDeque<Instant> fallos = new ArrayDeque<>(8);
        private Instant bloqueadoHasta;

        synchronized boolean fallar(Instant ahora, int maximo, Duration ventana, Duration bloqueo) {
            if (bloqueadoHasta != null) {
                if (ahora.isBefore(bloqueadoHasta)) return true;
                reiniciar();
            }
            purgar(ahora, ventana);
            fallos.addLast(ahora);
            if (fallos.size() >= maximo) {
                bloqueadoHasta = ahora.plus(bloqueo);
                fallos.clear();
                return true;
            }
            return false;
        }

        synchronized boolean estaBloqueado(Instant ahora, Duration ventana, Duration bloqueo) {
            if (bloqueadoHasta == null) {
                purgar(ahora, ventana);
                return false;
            }
            if (ahora.isBefore(bloqueadoHasta)) return true;
            reiniciar();
            return false;
        }

        synchronized boolean esVigente(Instant ahora, Duration ventana, Duration bloqueo) {
            if (bloqueadoHasta != null) {
                if (ahora.isBefore(bloqueadoHasta)) return true;
                reiniciar();
            }
            purgar(ahora, ventana);
            return !fallos.isEmpty();
        }

        synchronized long segundosRestantes(Instant ahora) {
            if (bloqueadoHasta == null || !ahora.isBefore(bloqueadoHasta)) return 0;
            long milisegundos = Duration.between(ahora, bloqueadoHasta).toMillis();
            return Math.max(0, (milisegundos + 999) / 1000);
        }

        private void purgar(Instant ahora, Duration ventana) {
            Instant desde = ahora.minus(ventana);
            while (!fallos.isEmpty() && !fallos.peekFirst().isAfter(desde)) fallos.pollFirst();
        }

        private void reiniciar() {
            fallos.clear();
            bloqueadoHasta = null;
        }
    }
}

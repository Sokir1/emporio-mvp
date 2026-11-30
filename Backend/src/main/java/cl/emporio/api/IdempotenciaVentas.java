package cl.emporio.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Idempotencia en memoria para {@code POST /api/v1/sales}.
 *
 * <p>Sin esta protección, un timeout de red seguido del reintento del cliente registra
 * dos ventas y descuenta el stock dos veces. El cliente puede mandar la cabecera
 * {@code Idempotency-Key} (UUID u opaca) y, si repite la misma clave, recibe exactamente
 * la primera respuesta guardada (estado y cuerpo) sin ejecutar la venta otra vez. Sin la
 * cabecera el comportamiento es el histórico: cada petición es una venta nueva y el
 * contrato no cambia para los clientes que no la usan.</p>
 *
 * <p>El almacenamiento es un {@link ConcurrentHashMap} en la memoria del proceso, como
 * corresponde a la instalación de una sola instancia del Emporio. Así no hacen falta
 * migraciones ni tablas y el reintento no toca la base. Cada clave se combina con el
 * usuario autenticado para que dos usuarios que casualmente usen la misma clave no
 * compartan la respuesta. La entrada expira a las 24 h por defecto
 * ({@code emporio.api.idempotencia.ttl}) y el mapa tiene un tope de 10.000 entradas por
 * defecto ({@code emporio.api.idempotencia.max-entradas}); al llenarse se descarta la
 * entrada completada más antigua.</p>
 *
 * <p>Concurrencia: dos peticiones simultáneas con la misma clave se serializan sobre el
 * monitor de su entrada. La primera ejecuta la venta; las demás esperan y reutilizan la
 * respuesta. Si la ejecución falla no se guarda nada, de modo que un reintento legítimo
 * puede volver a intentarla.</p>
 *
 * <p><strong>Limitación:</strong> al vivir en la memoria del proceso, el registro se
 * pierde al reiniciar la aplicación y no se comparte entre instancias. La instalación
 * actual es de una sola instancia (ver {@code docs/ARCHITECTURE.md}); si en el futuro se
 * despliegan varias, esta protección debe moverse a un almacén compartido (por ejemplo
 * la base de datos o Redis) o las réplicas podrían seguir duplicando una venta.</p>
 */
@Component
public final class IdempotenciaVentas {

    private static final Logger log = LoggerFactory.getLogger(IdempotenciaVentas.class);

    private static final String SEPARADOR = "\u0000";

    private final Duration ttl;
    private final int maxEntradas;
    private final Map<String, Entrada> entradas = new ConcurrentHashMap<>();

    public IdempotenciaVentas(
            @Value("${emporio.api.idempotencia.ttl:PT24H}") Duration ttl,
            @Value("${emporio.api.idempotencia.max-entradas:10000}") int maxEntradas) {
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            throw new IllegalStateException(
                "emporio.api.idempotencia.ttl debe ser una duración positiva (ISO-8601, por ejemplo PT24H)");
        }
        if (maxEntradas < 1) {
            throw new IllegalStateException("emporio.api.idempotencia.max-entradas debe ser mayor que 0");
        }
        this.ttl = ttl;
        this.maxEntradas = maxEntradas;
    }

    /**
     * Ejecuta la venta una sola vez por {@code (usuario, clave)} y guarda la respuesta
     * exitosa. Si la ejecución falla, la entrada se retira del registro para que un
     * reintento legítimo pueda volver a intentarla.
     *
     * @param usuario usuario autenticado que origina la venta (la clave se acota a él)
     * @param clave   valor de {@code Idempotency-Key}; si es nulo o vacío no hay idempotencia
     * @param operacion venta a ejecutar cuando la clave es nueva o ya expiró
     * @return la respuesta de esta petición o la guardada por la primera con la misma clave
     */
    public ResponseEntity<ApiDtos.SaleSummary> ejecutar(String usuario, String clave,
                                                        Supplier<ResponseEntity<ApiDtos.SaleSummary>> operacion) {
        if (clave == null || clave.isBlank()) {
            return operacion.get();
        }
        String claveInterna = (usuario == null ? "" : usuario) + SEPARADOR + clave.trim();
        while (true) {
            Instant ahora = Instant.now();
            Entrada entrada = entradas.get(claveInterna);
            if (entrada == null) {
                recortarSiHaceFalta();
                Entrada nueva = new Entrada(ahora.plus(ttl));
                Entrada previa = entradas.putIfAbsent(claveInterna, nueva);
                entrada = previa == null ? nueva : previa;
            }
            synchronized (entrada) {
                // La entrada pudo ser descartada por el tope mientras se esperaba el monitor.
                if (entradas.get(claveInterna) != entrada) {
                    continue;
                }
                if (!entrada.vigente(Instant.now())) {
                    entrada.renovar(Instant.now().plus(ttl));
                }
                if (entrada.respuesta != null) {
                    log.debug("Se reutiliza la respuesta guardada para la Idempotency-Key '{}'", clave);
                    return entrada.respuesta;
                }
                ResponseEntity<ApiDtos.SaleSummary> respuesta;
                try {
                    respuesta = operacion.get();
                } catch (RuntimeException e) {
                    // La venta falló: la entrada no puede quedar viva sin respuesta, porque
                    // nunca vencería y bloquearía los reintentos con la misma clave.
                    entradas.remove(claveInterna, entrada);
                    throw e;
                }
                entrada.respuesta = respuesta;
                return respuesta;
            }
        }
    }

    /**
     * Cantidad de claves registradas; solo para tests.
     *
     * @return número de entradas vivas, incluidas las que están en curso
     */
    int entradasRegistradas() {
        return entradas.size();
    }

    /**
     * Mantiene acotado el mapa: primero retira las entradas vencidas y, si aun así está
     * lleno, descarta la entrada completada más antigua. No se descartan entradas en
     * curso ({@code respuesta == null}) para no perder la protección de una petición viva.
     */
    private void recortarSiHaceFalta() {
        if (entradas.size() < maxEntradas) {
            return;
        }
        Instant ahora = Instant.now();
        entradas.entrySet().removeIf(registro -> registro.getValue().expirada(ahora));
        if (entradas.size() < maxEntradas) {
            return;
        }
        Map.Entry<String, Entrada> masAntigua = entradas.entrySet().stream()
            .filter(registro -> registro.getValue().respuesta != null)
            .min(Comparator.comparing(registro -> registro.getValue().expiraEn))
            .orElse(null);
        if (masAntigua == null) {
            // Todas las entradas están en curso: mejor pasarse un poco del tope que
            // perder la serialización de una venta que todavía se está ejecutando.
            return;
        }
        entradas.remove(masAntigua.getKey(), masAntigua.getValue());
        log.warn("El registro de idempotencia de ventas alcanzó el tope de {} entradas; "
            + "se descartó la más antigua", maxEntradas);
    }

    /** Respuesta guardada y vencimiento de una clave; el estado mutable se lee bajo su monitor. */
    private static final class Entrada {

        /** Se escribe bajo el monitor de la entrada y lo leen el tope y la expiración. */
        private volatile Instant expiraEn;

        /** Respuesta ya ejecutada; {@code null} mientras la venta está en curso o falló. */
        private volatile ResponseEntity<ApiDtos.SaleSummary> respuesta;

        private Entrada(Instant expiraEn) {
            this.expiraEn = expiraEn;
        }

        private boolean vigente(Instant ahora) {
            return expiraEn.isAfter(ahora);
        }

        private boolean expirada(Instant ahora) {
            return respuesta != null && !vigente(ahora);
        }

        /** Reinicia el vencimiento y descarta la respuesta de una clave que ya caducó. */
        private void renovar(Instant nuevoVencimiento) {
            this.respuesta = null;
            this.expiraEn = nuevoVencimiento;
        }
    }
}

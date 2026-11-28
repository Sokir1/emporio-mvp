package cl.emporio.service.metricas;

import cl.emporio.repository.LotRepository;
import cl.emporio.service.BusinessClock;
import cl.emporio.service.InventoryService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

/**
 * Métricas de negocio del Emporio, listas para conectar desde el dominio.
 *
 * <p>Los contadores se registran en el constructor, por lo que Prometheus los
 * expone en cero desde el arranque aunque todavía no reciban incrementos.</p>
 *
 * <p><strong>Pendiente de conexión</strong> (la tarea de dominio es dueña de
 * {@code InventoryService}, por eso aquí no se modifica):</p>
 * <ul>
 *   <li>{@code ventaCreada()} al final de {@code InventoryService.sell(...)}
 *       (antes de {@code return sale;}, línea 161);</li>
 *   <li>{@code anulada()} al final de {@code InventoryService.cancelSale(...)}
 *       (después de {@code sale.cancellationReason=reason;}, línea 176);</li>
 *   <li>{@code loteRecibido()} al final de {@code InventoryService.receive(...)}
 *       (después de {@code audit(...)}, línea 88).</li>
 * </ul>
 *
 * <p>El gauge de lotes aptos sí se calcula aquí porque solo lee
 * {@link LotRepository}; usa la misma regla FEFO de
 * {@link InventoryService#available} para no inventar otra definición de
 * "apto".</p>
 */
@Component
public class MetricasInventario {

    public static final String VENTAS_CREADAS = "emporio.ventas.creadas";
    public static final String VENTAS_ANULADAS = "emporio.ventas.anuladas";
    public static final String LOTES_RECIBIDOS = "emporio.lotes.recibidos";
    public static final String STOCK_LOTES_APTOS = "emporio.stock.lotes_aptos";

    private static final Logger log = LoggerFactory.getLogger(MetricasInventario.class);

    private final Counter ventasCreadas;
    private final Counter ventasAnuladas;
    private final Counter lotesRecibidos;
    private final LotRepository lotes;
    private final BusinessClock reloj;

    public MetricasInventario(MeterRegistry registry, LotRepository lotes, BusinessClock reloj) {
        this.lotes = lotes;
        this.reloj = reloj;
        this.ventasCreadas = Counter.builder(VENTAS_CREADAS)
                .description("Ventas registradas correctamente")
                .register(registry);
        this.ventasAnuladas = Counter.builder(VENTAS_ANULADAS)
                .description("Ventas anuladas")
                .register(registry);
        this.lotesRecibidos = Counter.builder(LOTES_RECIBIDOS)
                .description("Lotes de mercadería recibidos")
                .register(registry);
        Gauge.builder(STOCK_LOTES_APTOS, this, MetricasInventario::contarLotesAptos)
                .description("Lotes con stock disponible, calidad APTO y sin vencer")
                .register(registry);
    }

    /** A llamar al final de {@code InventoryService.sell(...)}. */
    public void ventaCreada() {
        ventasCreadas.increment();
    }

    /** A llamar al final de {@code InventoryService.cancelSale(...)}. */
    public void anulada() {
        ventasAnuladas.increment();
    }

    /** A llamar al final de {@code InventoryService.receive(...)}. */
    public void loteRecibido() {
        lotesRecibidos.increment();
    }

    /**
     * Se evalúa en cada scrape de Prometheus. Si la base no responde se devuelve
     * NaN en vez de romper el scrape completo: la serie queda como no disponible.
     */
    private double contarLotesAptos() {
        try {
            LocalDate hoy = reloj.today();
            return lotes.findAll().stream()
                    .filter(lote -> InventoryService.available(lote, hoy))
                    .count();
        } catch (RuntimeException ex) {
            log.warn("No se pudo calcular {}: {}", STOCK_LOTES_APTOS, ex.getMessage());
            return Double.NaN;
        }
    }
}

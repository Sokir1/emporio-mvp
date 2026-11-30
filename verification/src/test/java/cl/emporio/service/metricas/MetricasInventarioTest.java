package cl.emporio.service.metricas;

import cl.emporio.model.Location;
import cl.emporio.model.Lot;
import cl.emporio.model.Product;
import cl.emporio.repository.LocationRepository;
import cl.emporio.repository.LotRepository;
import cl.emporio.repository.MovementRepository;
import cl.emporio.repository.ProductRepository;
import cl.emporio.repository.SaleLineRepository;
import cl.emporio.repository.SaleRepository;
import cl.emporio.repository.SupplierRepository;
import cl.emporio.service.BusinessClock;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Contrato del gauge {@code emporio.stock.lotes_aptos}.
 *
 * <p>Antes el gauge recorría {@code lots.findAll()} en cada scrape, con asociaciones EAGER y
 * N+1. Ahora se resuelve con una consulta {@code count} agregada: esta prueba comprueba que el
 * valor sigue la regla FEFO (stock positivo, calidad APTO y sin vencer, con el vencimiento de
 * hoy todavía válido) y que medir el gauge no dispara más de dos sentencias SQL. Se ejecuta con
 * {@code hibernate.generate_statistics=true}, igual que {@code RendimientoTest}.</p>
 */
@SpringBootTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@DisplayName("Gauge de lotes aptos")
class MetricasInventarioTest {

    @Autowired private MeterRegistry registry;
    @Autowired private LotRepository lots;
    @Autowired private ProductRepository products;
    @Autowired private LocationRepository locations;
    @Autowired private SupplierRepository suppliers;
    @Autowired private SaleRepository sales;
    @Autowired private SaleLineRepository saleLines;
    @Autowired private MovementRepository movements;
    @Autowired private BusinessClock clock;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private SessionFactory sessionFactory;

    @BeforeEach
    void prepararDatos() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            movements.deleteAllInBatch();
            saleLines.deleteAllInBatch();
            sales.deleteAllInBatch();
            lots.deleteAllInBatch();
            products.deleteAllInBatch();
            locations.deleteAllInBatch();
            suppliers.deleteAllInBatch();
        });

        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            Location sala = new Location();
            sala.name = "Sala del gauge";
            sala.description = "Ubicación de la prueba de métricas";
            locations.save(sala);

            Product producto = new Product();
            producto.sku = "GAUGE-01";
            producto.name = "Almendra del gauge";
            producto.category = "Frutos secos";
            producto.unit = "kg";
            producto.minimumStock = new BigDecimal("1");
            producto.salePrice = new BigDecimal("1200");
            producto.active = true;
            producto.description = "Producto de la prueba de métricas";
            products.save(producto);

            lots.saveAll(List.of(
                lote(producto, sala, "APTO-VIGENTE", "5", clock.today().plusDays(10), "APTO"),
                lote(producto, sala, "APTO-SIN-FECHA", "3", null, "APTO"),
                lote(producto, sala, "APTO-VENCE-HOY", "1", clock.today(), "APTO"),
                lote(producto, sala, "APTO-VENCIDO", "5", clock.today().minusDays(1), "APTO"),
                lote(producto, sala, "APTO-SIN-STOCK", "0", clock.today().plusDays(10), "APTO"),
                lote(producto, sala, "RETENIDO", "4", clock.today().plusDays(10), "RETENIDO")));
        });
    }

    @Test
    @DisplayName("Cuenta los lotes aptos con la regla FEFO y como máximo dos consultas")
    void gaugeCuentaLotesAptosConUnaConsulta() {
        Statistics stats = sessionFactory.getStatistics();
        stats.setStatisticsEnabled(true);

        Gauge gauge = registry.get(MetricasInventario.STOCK_LOTES_APTOS).gauge();
        assertThat(gauge).as("gauge %s registrado", MetricasInventario.STOCK_LOTES_APTOS).isNotNull();

        // Calentamiento fuera de la medición: deja listo el EntityManager y la consulta.
        assertThat(gauge.value()).as("lotes aptos tras calentar").isEqualTo(3.0);

        stats.clear();
        double valor = gauge.value();
        long consultas = stats.getPrepareStatementCount();

        assertThat(valor)
            .as("lotes con stock positivo, calidad APTO y vencimiento >= hoy")
            .isEqualTo(3.0);
        assertThat(consultas)
            .as("consultas SQL del gauge (una agregada; se tolera una de calentamiento)")
            .isLessThanOrEqualTo(2);
    }

    private Lot lote(Product producto, Location ubicacion, String codigo, String cantidad,
                     LocalDate vence, String calidad) {
        Lot lote = new Lot();
        lote.product = producto;
        lote.location = ubicacion;
        lote.code = codigo;
        lote.quantity = new BigDecimal(cantidad);
        lote.unitCost = new BigDecimal("500");
        lote.receivedOn = clock.today();
        lote.expiresOn = vence;
        lote.quality = calidad;
        return lote;
    }
}

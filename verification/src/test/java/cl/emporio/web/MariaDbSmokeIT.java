package cl.emporio.web;

import cl.emporio.model.Location;
import cl.emporio.model.Lot;
import cl.emporio.model.Product;
import cl.emporio.model.Sale;
import cl.emporio.repository.LotRepository;
import cl.emporio.repository.ProductRepository;
import cl.emporio.service.BusinessClock;
import cl.emporio.service.InventoryService;
import cl.emporio.service.ReportesService;
import cl.emporio.service.command.LocationCommand;
import cl.emporio.service.command.ProductCommand;
import cl.emporio.service.command.ReceiveLotCommand;
import cl.emporio.service.command.SaleLineInput;
import cl.emporio.service.command.SellCommand;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Prueba de humo contra MariaDB real en Testcontainers. Verifica que Flyway aplique la
 * migración, que se pueda registrar producto y lote y que una venta mínima descuente el
 * stock y registre el total en la base de datos. Queda fuera del build rápido por la
 * etiqueta {@code mariadb-it}.
 */
@Tag("mariadb-it")
@SpringBootTest
@Testcontainers
@DisplayName("Humo de MariaDB real (Testcontainers)")
class MariaDbSmokeIT {

    @Container
    static final MariaDBContainer<?> MARIADB = new MariaDBContainer<>(
        DockerImageName.parse("mariadb:11.4"))
        .withDatabaseName("emporio_it")
        .withUsername("emporio_it")
        .withPassword("emporio-it-2026");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MARIADB::getJdbcUrl);
        registry.add("spring.datasource.username", MARIADB::getUsername);
        registry.add("spring.datasource.password", MARIADB::getPassword);
        registry.add("spring.datasource.driver-class-name", MARIADB::getDriverClassName);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.flyway.locations", () -> "classpath:db/migration");
    }

    @Autowired private InventoryService inventory;
    @Autowired private ReportesService reportes;
    @Autowired private BusinessClock clock;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ProductRepository products;
    @Autowired private LotRepository lots;

    @Test
    @DisplayName("Flyway, producto, lote y venta mínima funcionan sobre MariaDB real")
    void ventaMinimaSobreMariaDb() {
        Integer migraciones = jdbc.queryForObject(
            "select count(*) from flyway_schema_history where success = 1", Integer.class);
        assertThat(migraciones).isNotNull().isPositive();

        ProductCommand productoForm = new ProductCommand(null, "IT-MARIA-01", "Almendras MariaDB",
            "Frutos secos", "kg", BigDecimal.ZERO, new BigDecimal("1000"), "");
        Product producto = inventory.saveProduct(productoForm);

        LocationCommand ubicacionForm = new LocationCommand(null, "Sala MariaDB", "Estante de integración");
        Location ubicacion = inventory.saveLocation(ubicacionForm);

        ReceiveLotCommand entrada = new ReceiveLotCommand(producto.id, ubicacion.id, null, "IT-LOTE-01",
            new BigDecimal("10"), new BigDecimal("500"), clock.today(), clock.today().plusDays(30),
            "APTO", "Recepción de integración", "it-mariadb");
        Lot lote = inventory.receive(entrada);

        Sale venta = inventory.sell(new SellCommand(ubicacion.id,
            List.of(new SaleLineInput(producto.id, new BigDecimal("0.250"))), "EFECTIVO", "it-mariadb"));

        assertThat(venta.total).isEqualByComparingTo("250");
        assertThat(products.findBySkuIgnoreCase("IT-MARIA-01")).isPresent();

        Map<String, Object> filaVenta = jdbc.queryForMap(
            "select total, payment_method from sales where id = ?", venta.id);
        assertThat(new BigDecimal(filaVenta.get("total").toString())).isEqualByComparingTo("250");
        assertThat(filaVenta.get("payment_method")).isEqualTo("EFECTIVO");
        assertThat(jdbc.queryForObject(
            "select count(*) from sales where id = ? and cancelled = 0", Integer.class, venta.id))
            .isEqualTo(1);

        BigDecimal stock = jdbc.queryForObject(
            "select quantity from lots where id = ?", BigDecimal.class, lote.id);
        assertThat(stock).isNotNull().isEqualByComparingTo("9.750");
        assertThat(lots.findById(lote.id).orElseThrow().quantity).isEqualByComparingTo("9.750");

        assertThat(jdbc.queryForObject(
            "select count(*) from sale_lines where sale_id = ?", Integer.class, venta.id)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
            "select count(*) from movements where sale_id = ? and kind = 'VENTA'",
            Integer.class, venta.id)).isEqualTo(1);

        // El resumen del reporte usa el mismo mapeo contra MariaDB real: rango por
        // fecha, una consulta batch de líneas y costo/margen estimados por producto.
        ReportesService.ResumenVentas resumen = reportes.resumenVentas(clock.today(), clock.today());
        assertThat(resumen.cantidadVentas()).isEqualTo(1);
        assertThat(resumen.ingresoTotalCents()).isEqualTo(25_000L);
        assertThat(resumen.principales()).singleElement().satisfies(vendido -> {
            assertThat(vendido.cantidad()).isEqualByComparingTo("0.250");
            assertThat(vendido.ingresoCents()).isEqualTo(25_000L);
            assertThat(vendido.costoCents()).isEqualTo(12_500L);
            assertThat(vendido.margenCents()).isEqualTo(12_500L);
        });
    }
}

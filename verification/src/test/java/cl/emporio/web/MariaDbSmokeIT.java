package cl.emporio.web;

import cl.emporio.controller.Forms;
import cl.emporio.model.Location;
import cl.emporio.model.Lot;
import cl.emporio.model.Product;
import cl.emporio.model.Sale;
import cl.emporio.repository.LotRepository;
import cl.emporio.repository.ProductRepository;
import cl.emporio.service.BusinessClock;
import cl.emporio.service.InventoryService;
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

        Forms.ProductForm productoForm = new Forms.ProductForm();
        productoForm.sku = "IT-MARIA-01";
        productoForm.name = "Almendras MariaDB";
        productoForm.category = "Frutos secos";
        productoForm.unit = "kg";
        productoForm.minimumStock = BigDecimal.ZERO;
        productoForm.salePrice = new BigDecimal("1000");
        Product producto = inventory.saveProduct(null, productoForm);

        Forms.LocationForm ubicacionForm = new Forms.LocationForm();
        ubicacionForm.name = "Sala MariaDB";
        ubicacionForm.description = "Estante de integración";
        Location ubicacion = inventory.saveLocation(null, ubicacionForm);

        Forms.ReceiptForm entrada = new Forms.ReceiptForm();
        entrada.productId = producto.id;
        entrada.locationId = ubicacion.id;
        entrada.code = "IT-LOTE-01";
        entrada.quantity = new BigDecimal("10");
        entrada.unitCost = new BigDecimal("500");
        entrada.receivedOn = clock.today();
        entrada.expiresOn = clock.today().plusDays(30);
        entrada.quality = "APTO";
        entrada.reason = "Recepción de integración";
        Lot lote = inventory.receive(entrada, "it-mariadb");

        Sale venta = inventory.sell(ubicacion.id,
            List.of(new InventoryService.SaleItem(producto.id, new BigDecimal("0.250"))),
            "EFECTIVO", "it-mariadb");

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
    }
}

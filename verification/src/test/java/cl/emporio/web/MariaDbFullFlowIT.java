package cl.emporio.web;

import cl.emporio.model.Location;
import cl.emporio.model.Lot;
import cl.emporio.model.Product;
import cl.emporio.model.Sale;
import cl.emporio.repository.LotRepository;
import cl.emporio.repository.ProductRepository;
import cl.emporio.service.BusinessClock;
import cl.emporio.service.BusinessException;
import cl.emporio.service.InventoryService;
import cl.emporio.service.ReportesService;
import cl.emporio.service.command.CancelSaleCommand;
import cl.emporio.service.command.LocationCommand;
import cl.emporio.service.command.ProductCommand;
import cl.emporio.service.command.ReceiveLotCommand;
import cl.emporio.service.command.SaleLineInput;
import cl.emporio.service.command.SellCommand;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Suite de flujo completo contra un MariaDB 11.4 real en Testcontainers.
 *
 * <p>A diferencia de {@link MariaDbSmokeIT}, que solo prueba un camino mínimo,
 * aquí se ejercita el ciclo completo sobre el motor real:</p>
 *
 * <ul>
 *   <li>Flyway crea el esquema (V1 + V2) y Hibernate {@code ddl-auto=validate}
 *       arranca el contexto contra MariaDB 11.4 sin diferencias de mapeo.</li>
 *   <li>Asignación FEFO multi-lote: tres lotes con vencimientos distintos más un
 *       lote retenido; se consume primero el que vence antes, el lote sin
 *       vencimiento queda al final y una venta sin stock revierte por completo
 *       sin dejar venta, líneas ni movimientos a medias.</li>
 *   <li>Bloqueo pesimista real: ocho hilos venden los mismos dos productos en
 *       orden invertido ({@code [A, B]} y {@code [B, A]}); el
 *       {@code SELECT ... FOR UPDATE} de MariaDB serializa las ventas, no hay
 *       deadlocks, ninguna cantidad queda negativa y el stock se conserva
 *       exactamente (las ventas que no caben revierten completas).</li>
 *   <li>Anulación completa: {@code cancelSale} restituye cada tramo a su lote
 *       original, deja la venta marcada y audita los movimientos, manteniendo
 *       el invariante {@code sum(movements.quantity) == lots.quantity} en todos
 *       los lotes.</li>
 * </ul>
 *
 * <p>Queda fuera del build rápido por la etiqueta {@code mariadb-it}; se pide
 * con {@code -Dgroups=mariadb-it -DexcludedGroups=} (el POM excluye la etiqueta
 * por defecto).</p>
 */
@Tag("mariadb-it")
@SpringBootTest
@Testcontainers
@DisplayName("Flujo completo sobre MariaDB 11.4 real (Testcontainers)")
class MariaDbFullFlowIT {

    private static final String ACTOR = "cajera-it";
    private static final String PRECIO_KG = "1000";

    /** Etiqueta única por corrida: los tests comparten la misma base y no deben chocar. */
    private static final String CORRIDA = Long.toString(System.nanoTime(), 36).toUpperCase(Locale.ROOT);
    private static final AtomicInteger SECUENCIA = new AtomicInteger();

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
        // Captura el SQL real que Hibernate envía a MariaDB: el test de
        // concurrencia la usa para comprobar que el bloqueo es FOR UPDATE.
        registry.add("spring.jpa.properties.hibernate.session_factory.statement_inspector",
            () -> ConsultasCapturadas.class.getName());
    }

    @Autowired private InventoryService inventory;
    @Autowired private BusinessClock clock;
    @Autowired private ReportesService reportes;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private Environment environment;
    @Autowired private ProductRepository products;
    @Autowired private LotRepository lots;

    @Test
    @DisplayName("Flyway crea el esquema y Hibernate ddl-auto=validate lo valida contra MariaDB 11.4")
    void flywayCreaElEsquemaYHibernateValida() {
        assertThat(environment.getProperty("spring.jpa.hibernate.ddl-auto")).isEqualTo("validate");
        assertThat(environment.getProperty("spring.flyway.enabled")).isEqualTo("true");

        String version = jdbc.queryForObject("select version()", String.class);
        assertThat(version).as("imagen mariadb:11.4").isNotNull().startsWith("11.4");
        assertThat(jdbc.queryForObject("select database()", String.class)).isEqualTo("emporio_it");

        List<Map<String, Object>> historial = jdbc.queryForList(
            "select version, description, success from flyway_schema_history order by installed_rank");
        assertThat(historial).as("V1, V2 y V3 aplicadas por Flyway").hasSize(3);
        assertThat(historial).extracting(fila -> Objects.toString(fila.get("version")))
            .containsExactly("1", "2", "3");
        assertThat(historial).allSatisfy(fila ->
            assertThat(String.valueOf(fila.get("success"))).isIn("true", "1"));

        List<String> tablas = jdbc.queryForList("""
            select table_name from information_schema.tables
            where table_schema = database()
            order by table_name
            """, String.class).stream().map(nombre -> nombre.toLowerCase(Locale.ROOT)).toList();
        assertThat(tablas)
            .contains("app_users", "products", "locations", "suppliers", "lots", "sales",
                "sale_lines", "movements", "flyway_schema_history");
        assertThat(jdbc.queryForObject("""
            select count(*) from information_schema.tables
            where table_schema = database() and engine <> 'InnoDB'
            """, Integer.class)).as("todas las tablas son InnoDB").isZero();

        List<String> indices = jdbc.queryForList("""
            select distinct index_name from information_schema.statistics
            where table_schema = database()
            """, String.class).stream().map(nombre -> nombre.toLowerCase(Locale.ROOT)).toList();
        assertThat(indices)
            .as("los índices de las migraciones V2 y V3 existen en MariaDB")
            .contains("ix_lot_product_expiry_received", "ix_lot_location", "ix_sale_created_desc",
                "ix_sale_line_sale", "ix_movement_created_desc", "ix_movement_lot",
                "ix_product_active_name", "ix_sale_cancelled_created",
                "ix_lot_fefo_completo", "ix_lot_quality_expiry",
                "ix_sale_payment_created", "ix_movement_kind_created");

        // El mapeo JPA se probó al arrancar: ddl-auto=validate habría fallado con
        // cualquier diferencia de columnas. Esta escritura/lectura lo confirma.
        Product producto = producto("ESQUEMA");
        assertThat(products.findById(producto.id)).isPresent();
        assertThat(jdbc.queryForObject("select sku from products where id = ?", String.class, producto.id))
            .isEqualTo(producto.sku);
        assertThat(lots.findAll()).isNotNull();
    }

    @Test
    @DisplayName("FEFO multi-lote: vencimiento más próximo primero, lote sin vencimiento al final y rollback íntegro")
    void fefoMultiLoteYRollbackPorStockInsuficiente() {
        Product producto = producto("FEFO");
        Location sala = ubicacion("Sala FEFO");
        LocalDate hoy = clock.today();

        Lot proximo = recibir(producto, sala, "FEFO-PROXIMO", "4",
            hoy.minusDays(20), hoy.plusDays(5), "APTO");
        Lot intermedio = recibir(producto, sala, "FEFO-INTERMEDIO", "5",
            hoy.minusDays(15), hoy.plusDays(20), "APTO");
        Lot sinVencimiento = recibir(producto, sala, "FEFO-SIN-VENCIMIENTO", "6",
            hoy.minusDays(10), null, "APTO");
        Lot retenido = recibir(producto, sala, "FEFO-RETENIDO", "9",
            hoy.minusDays(30), hoy.plusDays(2), "RETENIDO");

        Sale venta = vender(sala, producto, "12");
        assertThat(venta.total).isEqualByComparingTo("12000");

        assertThat(stockEnBase(proximo.id)).as("el lote que vence antes se agota primero").isEqualByComparingTo("0");
        assertThat(stockEnBase(intermedio.id)).as("sigue el segundo vencimiento").isEqualByComparingTo("0");
        assertThat(stockEnBase(sinVencimiento.id)).as("el lote sin vencimiento se consume al final").isEqualByComparingTo("3");
        assertThat(stockEnBase(retenido.id)).as("un lote RETENIDO no es vendible").isEqualByComparingTo("9");

        List<Map<String, Object>> tramos = jdbc.queryForList(
            "select lot_id, quantity, subtotal from sale_lines where sale_id = ? order by id", venta.id);
        assertThat(tramos).hasSize(3);
        assertThat(tramos).extracting(fila -> numero(fila.get("lot_id")))
            .as("tramos en orden FEFO")
            .containsExactly(proximo.id, intermedio.id, sinVencimiento.id);
        assertThat(tramos).extracting(fila -> decimal(fila.get("quantity")).stripTrailingZeros().toPlainString())
            .containsExactly("4", "5", "3");
        assertThat(tramos).extracting(fila -> decimal(fila.get("subtotal")).stripTrailingZeros().toPlainString())
            .containsExactly("4000", "5000", "3000");
        assertThat(tramos.stream().map(fila -> decimal(fila.get("subtotal")))
                .reduce(BigDecimal.ZERO, BigDecimal::add))
            .as("la suma de subtotales es el total de la venta")
            .isEqualByComparingTo(venta.total);

        List<Map<String, Object>> movimientos = jdbc.queryForList(
            "select lot_id, kind, quantity from movements where sale_id = ? order by id", venta.id);
        assertThat(movimientos).hasSize(3);
        assertThat(movimientos).extracting(fila -> String.valueOf(fila.get("kind")))
            .containsExactly("VENTA", "VENTA", "VENTA");
        assertThat(movimientos).extracting(fila -> decimal(fila.get("quantity")).stripTrailingZeros().toPlainString())
            .containsExactly("-4", "-5", "-3");
        assertThat(jdbc.queryForObject(
            "select count(*) from sale_lines where lot_id = ?", Integer.class, retenido.id))
            .as("el lote retenido no participa de la venta").isZero();

        verificarInvarianteDeMovimientos();
        sinCantidadesNegativas();

        // Rollback completo: pedir 3.001 kg con 3 kg disponibles debe revertir la
        // venta entera (no queda fila en sales, ni líneas, ni movimientos).
        int ventasAntes = contar("sales");
        int lineasAntes = contar("sale_lines");
        int movimientosAntes = contar("movements");

        assertThatThrownBy(() -> vender(sala, producto, "3.001"))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("Stock insuficiente");

        assertThat(contar("sales")).as("la venta fallida no deja cabecera").isEqualTo(ventasAntes);
        assertThat(contar("sale_lines")).as("la venta fallida no deja líneas").isEqualTo(lineasAntes);
        assertThat(contar("movements")).as("la venta fallida no deja movimientos").isEqualTo(movimientosAntes);
        assertThat(stockEnBase(proximo.id)).isEqualByComparingTo("0");
        assertThat(stockEnBase(intermedio.id)).isEqualByComparingTo("0");
        assertThat(stockEnBase(sinVencimiento.id)).isEqualByComparingTo("3");

        verificarInvarianteDeMovimientos();
        sinCantidadesNegativas();
    }

    @Test
    @DisplayName("FOR UPDATE real: 8 ventas concurrentes en orden invertido sin deadlocks ni stock negativo")
    void bloqueoForUpdateConcurrenteConservaElStock() throws Exception {
        Product productoA = producto("CONC-A");
        Product productoB = producto("CONC-B");
        Location sala = ubicacion("Sala concurrencia");
        LocalDate hoy = clock.today();

        Lot loteA = recibir(productoA, sala, "CONC-A", "12", hoy.minusDays(5), hoy.plusDays(30), "APTO");
        Lot loteB = recibir(productoB, sala, "CONC-B", "6", hoy.minusDays(5), hoy.plusDays(30), "APTO");

        ConsultasCapturadas.SQL.clear();

        int hilos = 8;
        CountDownLatch enMarcha = new CountDownLatch(hilos);
        CountDownLatch disparo = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(hilos);
        List<Future<Resultado>> futuros = new ArrayList<>();

        try {
            for (int i = 0; i < hilos; i++) {
                boolean invertido = i % 2 == 1;
                futuros.add(pool.submit(() -> {
                    enMarcha.countDown();
                    disparo.await(30, TimeUnit.SECONDS);
                    try {
                        // El servicio ordena los bloqueos por id de producto aunque
                        // los ítems lleguen en orden invertido: ésta es la prueba de
                        // que el orden de bloqueo evita el deadlock en MariaDB.
                        List<SaleLineInput> items = invertido
                            ? List.of(new SaleLineInput(productoB.id, new BigDecimal("2")),
                                      new SaleLineInput(productoA.id, new BigDecimal("2")))
                            : List.of(new SaleLineInput(productoA.id, new BigDecimal("2")),
                                      new SaleLineInput(productoB.id, new BigDecimal("2")));
                        Sale venta = inventory.sell(new SellCommand(sala.id, items, "EFECTIVO",
                            invertido ? "cajera-inversa" : "cajera-directa"));
                        return new Resultado(venta.id, null);
                    } catch (Throwable error) {
                        return new Resultado(null, error);
                    }
                }));
            }

            assertThat(enMarcha.await(30, TimeUnit.SECONDS)).as("los 8 hilos arrancaron").isTrue();
            disparo.countDown();

            List<Resultado> resultados = new ArrayList<>();
            for (Future<Resultado> futuro : futuros) {
                resultados.add(futuro.get(120, TimeUnit.SECONDS));
            }

            List<Resultado> exitosas = resultados.stream().filter(Resultado::correcta).toList();
            List<Throwable> fallos = resultados.stream().map(Resultado::error).filter(Objects::nonNull).toList();

            // B solo tiene 6 kg y cada venta pide 2 kg de A y 2 kg de B: caben 3 ventas.
            assertThat(exitosas).as("exactamente 3 ventas caben en el stock de B").hasSize(3);
            assertThat(fallos).as("las otras 5 ventas se rechazan por stock").hasSize(5);
            assertThat(fallos).allSatisfy(error -> {
                assertThat(error).isInstanceOf(BusinessException.class);
                assertThat(error.getMessage()).contains("Stock insuficiente");
                String mensaje = error.getMessage() == null ? "" : error.getMessage().toLowerCase(Locale.ROOT);
                assertThat(mensaje).as("sin deadlocks de InnoDB").doesNotContain("deadlock");
                assertThat(mensaje).as("sin lock wait timeout").doesNotContain("lock wait timeout");
            });

            assertThat(ConsultasCapturadas.SQL)
                .as("Hibernate envió SELECT ... FOR UPDATE sobre products a MariaDB")
                .anyMatch(sql -> sql.toLowerCase(Locale.ROOT)
                    .matches("(?s).*select.*from\\s+products.*for\\s+update.*"));

            // Conservación exacta: A vendió 6 de 12 y B 6 de 6; nunca por debajo de cero.
            assertThat(stockEnBase(loteA.id)).isEqualByComparingTo("6");
            assertThat(stockEnBase(loteB.id)).isEqualByComparingTo("0");
            sinCantidadesNegativas();
            assertThat(jdbc.queryForObject(
                "select coalesce(sum(quantity), 0) from movements where lot_id = ? and kind = 'VENTA'",
                BigDecimal.class, loteA.id)).isEqualByComparingTo("-6");
            assertThat(jdbc.queryForObject(
                "select coalesce(sum(quantity), 0) from movements where lot_id = ? and kind = 'VENTA'",
                BigDecimal.class, loteB.id)).isEqualByComparingTo("-6");

            // Las transacciones rechazadas revirtieron por completo: cada venta
            // persistida tiene exactamente una línea de A y una de B.
            List<Map<String, Object>> lineasPorVenta = jdbc.queryForList("""
                select sl.sale_id as venta, count(*) as lineas,
                       sum(case when sl.lot_id = ? then 1 else 0 end) as de_a,
                       sum(case when sl.lot_id = ? then 1 else 0 end) as de_b
                from sale_lines sl
                where sl.lot_id in (?, ?)
                group by sl.sale_id
                """, loteA.id, loteB.id, loteA.id, loteB.id);
            assertThat(lineasPorVenta).hasSize(3).allSatisfy(fila -> {
                assertThat(numero(fila.get("lineas"))).isEqualTo(2L);
                assertThat(numero(fila.get("de_a"))).isEqualTo(1L);
                assertThat(numero(fila.get("de_b"))).isEqualTo(1L);
            });
            assertThat(jdbc.queryForList("""
                select s.total from sales s
                where s.id in (select sl.sale_id from sale_lines sl where sl.lot_id in (?, ?))
                order by s.id
                """, BigDecimal.class, loteA.id, loteB.id))
                .as("tres ventas persistidas de 2 kg de A + 2 kg de B")
                .hasSize(3)
                .allSatisfy(total -> assertThat(total).isEqualByComparingTo("4000"));
            assertThat(jdbc.queryForObject("""
                select count(*) from movements where lot_id in (?, ?)
                """, Integer.class, loteA.id, loteB.id))
                .as("2 ENTRADA + 3 ventas x 2 productos; las fallidas no dejaron rastro")
                .isEqualTo(8);

            verificarInvarianteDeMovimientos();
        } finally {
            disparo.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    @DisplayName("cancelSale restituye cada lote y mantiene sum(movements.quantity) == lots.quantity")
    void anulacionRestituyeLotesYConservaElInvariante() {
        Product producto = producto("ANULA");
        Location sala = ubicacion("Sala anulación");
        LocalDate hoy = clock.today();

        Lot primero = recibir(producto, sala, "ANULA-PRIMERO", "2", hoy.minusDays(10), hoy.plusDays(3), "APTO");
        Lot segundo = recibir(producto, sala, "ANULA-SEGUNDO", "3", hoy.minusDays(8), hoy.plusDays(10), "APTO");
        Lot tercero = recibir(producto, sala, "ANULA-TERCERO", "4", hoy.minusDays(6), hoy.plusDays(30), "APTO");

        Sale venta = vender(sala, producto, "6");
        assertThat(venta.total).isEqualByComparingTo("6000");
        assertThat(stockEnBase(primero.id)).isEqualByComparingTo("0");
        assertThat(stockEnBase(segundo.id)).isEqualByComparingTo("0");
        assertThat(stockEnBase(tercero.id)).isEqualByComparingTo("3");
        assertThat(contar("sale_lines where sale_id = " + venta.id)).isEqualTo(3);

        String motivo = "Cliente devuelve el pedido";
        inventory.cancelSale(new CancelSaleCommand(venta.id, motivo, "supervisor"));

        Map<String, Object> filaVenta = jdbc.queryForMap(
            "select total, cancelled, cancellation_reason from sales where id = ?", venta.id);
        assertThat(String.valueOf(filaVenta.get("cancelled"))).isIn("true", "1");
        assertThat(filaVenta.get("cancellation_reason")).isEqualTo(motivo);
        assertThat(decimal(filaVenta.get("total"))).isEqualByComparingTo("6000");

        assertThat(stockEnBase(primero.id)).as("restitución exacta del primer tramo").isEqualByComparingTo("2");
        assertThat(stockEnBase(segundo.id)).as("restitución exacta del segundo tramo").isEqualByComparingTo("3");
        assertThat(stockEnBase(tercero.id)).as("restitución exacta del tercer tramo").isEqualByComparingTo("4");
        assertThat(jdbc.queryForObject(
            "select coalesce(sum(quantity), 0) from lots where product_id = ?",
            BigDecimal.class, producto.id)).as("el total vuelve al stock original").isEqualByComparingTo("9");

        List<Map<String, Object>> anulaciones = jdbc.queryForList("""
            select lot_id, quantity, actor, reason, sale_id
            from movements where sale_id = ? and kind = 'ANULACIÓN'
            order by id
            """, venta.id);
        assertThat(anulaciones).hasSize(3);
        assertThat(anulaciones).extracting(fila -> numero(fila.get("lot_id")))
            .containsExactly(primero.id, segundo.id, tercero.id);
        assertThat(anulaciones).extracting(fila -> decimal(fila.get("quantity")).stripTrailingZeros().toPlainString())
            .containsExactly("2", "3", "1");
        assertThat(anulaciones).allSatisfy(fila -> {
            assertThat(fila.get("actor")).isEqualTo("supervisor");
            assertThat(fila.get("reason")).isEqualTo(motivo);
            assertThat(numero(fila.get("sale_id"))).isEqualTo(venta.id);
        });

        verificarInvarianteDeMovimientos();
        sinCantidadesNegativas();

        // Anular dos veces no vuelve a sumar stock ni duplica la auditoría.
        int anulacionesAntes = contar("movements where kind = 'ANULACIÓN'");
        assertThatThrownBy(() -> inventory.cancelSale(new CancelSaleCommand(venta.id, "Segundo intento", "supervisor")))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("ya está anulada");
        assertThat(contar("movements where kind = 'ANULACIÓN'")).isEqualTo(anulacionesAntes);
        assertThat(stockEnBase(primero.id)).isEqualByComparingTo("2");
        assertThat(stockEnBase(segundo.id)).isEqualByComparingTo("3");
        assertThat(stockEnBase(tercero.id)).isEqualByComparingTo("4");

        verificarInvarianteDeMovimientos();
    }

    // --- Utilidades de datos ---------------------------------------------------

    private Product producto(String etiqueta) {
        String sufijo = unico(etiqueta);
        return inventory.saveProduct(new ProductCommand(null, "IT-" + sufijo, "Producto " + sufijo,
            "Frutos secos", "kg", BigDecimal.ZERO, new BigDecimal(PRECIO_KG),
            "Datos de integración MariaDB"));
    }

    private Location ubicacion(String etiqueta) {
        String sufijo = unico(etiqueta);
        return inventory.saveLocation(new LocationCommand(null, "Ubicación " + sufijo,
            "Referencia de integración " + sufijo));
    }

    private Lot recibir(Product producto, Location sala, String etiqueta, String cantidad,
                        LocalDate recibidoEl, LocalDate venceEl, String calidad) {
        return inventory.receive(new ReceiveLotCommand(
            producto.id, sala.id, null, "IT-" + unico(etiqueta), new BigDecimal(cantidad),
            new BigDecimal("500"), recibidoEl, venceEl, calidad,
            "Recepción de integración " + etiqueta, ACTOR));
    }

    private Sale vender(Location sala, Product producto, String cantidad) {
        return inventory.sell(new SellCommand(sala.id,
            List.of(new SaleLineInput(producto.id, new BigDecimal(cantidad))),
            "EFECTIVO", ACTOR));
    }

    private static String unico(String etiqueta) {
        return etiqueta + "-" + CORRIDA + "-" + SECUENCIA.incrementAndGet();
    }

    // --- Utilidades de verificación -------------------------------------------

    private BigDecimal stockEnBase(Long loteId) {
        BigDecimal cantidad = jdbc.queryForObject(
            "select quantity from lots where id = ?", BigDecimal.class, loteId);
        assertThat(cantidad).isNotNull();
        return cantidad;
    }

    private int contar(String desdeDonde) {
        Integer total = jdbc.queryForObject("select count(*) from " + desdeDonde, Integer.class);
        return total == null ? -1 : total;
    }

    /** Invariante de auditoría: cada cambio de stock tiene su movimiento y viceversa. */
    private void verificarInvarianteDeMovimientos() {
        List<Map<String, Object>> filas = jdbc.queryForList("""
            select l.id as lote, l.quantity as cantidad, coalesce(sum(m.quantity), 0) as movimientos
            from lots l
            left join movements m on m.lot_id = l.id
            group by l.id, l.quantity
            order by l.id
            """);
        assertThat(filas).isNotEmpty();
        for (Map<String, Object> fila : filas) {
            assertThat(decimal(fila.get("movimientos")))
                .as("lote %s: sum(movements.quantity) debe igualar lots.quantity (%s)",
                    fila.get("lote"), decimal(fila.get("cantidad")))
                .isEqualByComparingTo(decimal(fila.get("cantidad")));
        }

        // La conciliación del reporte usa la consulta agregada compartida con la
        // API; sobre MariaDB real debe ver los mismos lotes y ningún descuadre.
        ReportesService.Conciliacion conciliacion = reportes.conciliar();
        assertThat(conciliacion.consistente())
            .as("la consulta agregada del reporte no encuentra descuadres en MariaDB")
            .isTrue();
        assertThat(conciliacion.lotesRevisados())
            .as("la conciliación del reporte revisa los mismos lotes que el SQL")
            .isEqualTo(filas.size());
    }

    private void sinCantidadesNegativas() {
        assertThat(jdbc.queryForObject(
            "select count(*) from lots where quantity < 0", Integer.class))
            .as("ningún lote puede quedar con stock negativo").isZero();
    }

    private static BigDecimal decimal(Object valor) {
        return new BigDecimal(valor.toString());
    }

    private static long numero(Object valor) {
        return ((Number) valor).longValue();
    }

    /** Resultado de una venta concurrente: id de la venta o el error con que falló. */
    private record Resultado(Long ventaId, Throwable error) {
        boolean correcta() {
            return error == null;
        }
    }

    /**
     * Inspector de sentencias: guarda el SQL que Hibernate manda a MariaDB para
     * poder afirmar que el bloqueo pesimista viaja como {@code FOR UPDATE}.
     */
    public static class ConsultasCapturadas implements StatementInspector {

        static final List<String> SQL = Collections.synchronizedList(new ArrayList<>());

        @Override
        public String inspect(String sql) {
            SQL.add(sql);
            return sql;
        }
    }
}

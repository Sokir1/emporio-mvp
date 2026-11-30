package cl.emporio;

import cl.emporio.model.*;
import cl.emporio.repository.*;
import cl.emporio.service.*;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Medición reproducible del número de sentencias SQL de una pantalla de listado.
 *
 * <p>Se ejecuta con {@code hibernate.generate_statistics=true} y recorre las cuatro
 * pantallas que antes cargaban el historial completo en memoria. El conteo se imprime
 * con el prefijo {@code PERF|}; sirve como evidencia en {@code docs/RENDIMIENTO.md}
 * y como alarma si un cambio futuro vuelve a introducir N+1.</p>
 */
@SpringBootTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@AutoConfigureMockMvc
class RendimientoTest {
    private static final int PRODUCTOS = 20;
    private static final int LOTES_POR_PRODUCTO = 3;
    private static final int VENTAS = 150;
    private static final int MOVIMIENTOS = 300;

    @Autowired InventoryQueries queries;
    @Autowired ProductRepository products;
    @Autowired LotRepository lots;
    @Autowired LocationRepository locations;
    @Autowired SupplierRepository suppliers;
    @Autowired SaleRepository sales;
    @Autowired SaleLineRepository lines;
    @Autowired MovementRepository movements;
    @Autowired BusinessClock clock;
    @Autowired PlatformTransactionManager tm;
    @Autowired MockMvc mvc;
    @Autowired SessionFactory sessionFactory;
    @Autowired ReportesService reportes;

    @BeforeEach void sembrarDatos() {
        new TransactionTemplate(tm).executeWithoutResult(tx -> {
            movements.deleteAllInBatch(); lines.deleteAllInBatch(); sales.deleteAllInBatch();
            lots.deleteAllInBatch(); products.deleteAllInBatch(); locations.deleteAllInBatch(); suppliers.deleteAllInBatch();

            Location sala = new Location(); sala.name = "Sala"; sala.description = "Estante principal";
            Location camara = new Location(); camara.name = "Cámara"; camara.description = "Frío";
            locations.saveAll(List.of(sala, camara));

            List<Product> catalogo = new ArrayList<>();
            for (int i = 0; i < PRODUCTOS; i++) {
                Product p = new Product();
                p.sku = "PERF-" + i; p.name = "Producto " + i; p.category = "Frutos secos";
                p.unit = "kg"; p.minimumStock = new BigDecimal("2"); p.salePrice = new BigDecimal(1000 + i);
                p.active = i % 10 != 9; p.description = "Producto de medición";
                catalogo.add(p);
            }
            products.saveAll(catalogo);

            List<Lot> existencias = new ArrayList<>();
            for (int i = 0; i < catalogo.size(); i++) {
                for (int j = 0; j < LOTES_POR_PRODUCTO; j++) {
                    Lot l = new Lot();
                    l.product = catalogo.get(i); l.location = j == 0 ? sala : camara;
                    l.code = "LOTE-" + i + "-" + j; l.quantity = new BigDecimal(10 + i + j);
                    l.unitCost = new BigDecimal(500); l.receivedOn = clock.today().minusDays(20L + j);
                    l.expiresOn = j == 0 ? clock.today().plusDays(5) : clock.today().plusDays(60);
                    l.quality = "APTO";
                    existencias.add(l);
                }
            }
            lots.saveAll(existencias);

            List<Sale> ventas = new ArrayList<>();
            for (int i = 0; i < VENTAS; i++) {
                Sale s = new Sale();
                s.createdAt = LocalDateTime.now().minusMinutes(i); s.actor = "admin";
                s.paymentMethod = "EFECTIVO"; s.total = new BigDecimal(1000 + i); s.cancelled = i % 25 == 0;
                ventas.add(s);
            }
            sales.saveAll(ventas);

            List<Movement> historial = new ArrayList<>();
            for (int i = 0; i < MOVIMIENTOS; i++) {
                Movement m = new Movement();
                m.lot = existencias.get(i % existencias.size()); m.createdAt = LocalDateTime.now().minusMinutes(i);
                m.kind = i % 3 == 0 ? "ENTRADA" : "AJUSTE"; m.quantity = new BigDecimal("1.000");
                m.actor = "admin"; m.reason = "Medición de rendimiento";
                historial.add(m);
            }
            movements.saveAll(historial);
        });
    }

    @Test @WithMockUser(username = "admin", roles = "ADMIN")
    void pantallasDeListadoSeMidenConEstadisticasDeHibernate() throws Exception {
        Statistics stats = sessionFactory.getStatistics();
        stats.setStatisticsEnabled(true);
        // Una pasada previa compila plantillas y calienta la sesión; no se cuenta.
        for (String path : List.of("/ventas", "/movimientos", "/productos", "/bodega")) {
            mvc.perform(get(path)).andExpect(status().isOk());
        }
        for (String path : List.of("/ventas", "/movimientos", "/productos", "/bodega")) {
            stats.clear();
            long inicio = System.nanoTime();
            mvc.perform(get(path)).andExpect(status().isOk());
            long ms = (System.nanoTime() - inicio) / 1_000_000;
            long consultas = stats.getPrepareStatementCount();
            System.out.println("PERF|" + path + "|consultas=" + consultas + "|ms=" + ms);
            long maximo = switch (path) {
                case "/productos" -> 6;
                case "/bodega" -> 5;
                default -> 4;
            };
            org.assertj.core.api.Assertions.assertThat(consultas)
                .as("consultas SQL de " + path)
                .isLessThanOrEqualTo(maximo);
        }
    }

    /**
     * El resumen del reporte ejecutivo debe resolver el período y sus líneas en SQL:
     * como máximo dos consultas sin importar cuántas ventas haya, con {@code hasta}
     * aplicado en la base y la misma agregación de costo/margen del reporte.
     */
    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    @DisplayName("resumenVentas respeta hasta en SQL y no hace N+1")
    void resumenVentasRespetaHastaYNoHaceN1() {
        LocalDate desde = clock.today().minusDays(1);
        LocalDate hasta = clock.today();
        new TransactionTemplate(tm).executeWithoutResult(tx -> {
            movements.deleteAllInBatch(); lines.deleteAllInBatch(); sales.deleteAllInBatch();
            lots.deleteAllInBatch(); products.deleteAllInBatch(); locations.deleteAllInBatch(); suppliers.deleteAllInBatch();

            Location sala = new Location();
            sala.name = "Sala del resumen"; sala.description = "Consulta batch del reporte";
            locations.save(sala);

            List<Product> catalogo = List.of(
                producto("RES-ALMENDRA", "Almendra del resumen", "1000"),
                producto("RES-NUEZ", "Nuez del resumen", "1500"),
                producto("RES-BORDE", "Producto de borde", "250"));
            products.saveAll(catalogo);

            Lot loteAlmendra = lote(catalogo.get(0), sala, "RES-LOTE-ALMENDRA", "600");
            Lot loteNuez = lote(catalogo.get(1), sala, "RES-LOTE-NUEZ", "900");
            Lot loteBorde = lote(catalogo.get(2), sala, "RES-LOTE-BORDE", "100");
            lots.saveAll(List.of(loteAlmendra, loteNuez, loteBorde));

            // 40 ventas dentro del período, dos líneas cada una y total consistente.
            for (int i = 0; i < 40; i++) {
                Sale venta = venta(clock.now().minusMinutes(i + 1L), new BigDecimal("5000"));
                sales.save(venta);
                lines.saveAll(List.of(
                    linea(venta, loteAlmendra, "2", "1000", "2000"),
                    linea(venta, loteNuez, "2", "1500", "3000")));
            }
            // Bordes inclusivos (primer instante de desde y último de hasta) y una
            // venta de cada día vecino, que el filtro SQL debe dejar fuera.
            sembrarVentaDeBorde(loteBorde, desde.atStartOfDay(), "250");
            sembrarVentaDeBorde(loteBorde, hasta.atTime(23, 59, 59), "250");
            sembrarVentaDeBorde(loteBorde, desde.minusDays(1).atTime(23, 59, 59), "999999");
            sembrarVentaDeBorde(loteBorde, hasta.plusDays(1).atStartOfDay(), "999999");
        });

        reportes.resumenVentas(desde, hasta); // calienta la consulta; no se mide.

        Statistics stats = sessionFactory.getStatistics();
        stats.setStatisticsEnabled(true);
        stats.clear();
        ReportesService.ResumenVentas resumen = reportes.resumenVentas(desde, hasta);
        long consultas = stats.getPrepareStatementCount();
        System.out.println("PERF|resumenVentas|consultas=" + consultas + "|ventas=42");

        assertThat(consultas)
            .as("consultas SQL del resumen de ventas")
            .isLessThanOrEqualTo(2);
        assertThat(resumen.cantidadVentas())
            .as("las ventas de los días vecinos quedan fuera del período")
            .isEqualTo(42);
        assertThat(resumen.ingresoTotalCents())
            .as("40 × $5.000 + dos bordes de $250; las ventas vecinas no suman")
            .isEqualTo(20_050_000L);
        assertThat(resumen.principales()).hasSize(3);

        ReportesService.ProductoVendido nuez = resumen.principales().get(0);
        assertThat(nuez.sku()).isEqualTo("RES-NUEZ");
        assertThat(nuez.cantidad()).isEqualByComparingTo("80");
        assertThat(nuez.ingresoCents()).isEqualTo(12_000_000L);
        assertThat(nuez.costoCents()).isEqualTo(7_200_000L);
        assertThat(nuez.margenCents()).isEqualTo(4_800_000L);

        ReportesService.ProductoVendido almendra = resumen.principales().get(1);
        assertThat(almendra.sku()).isEqualTo("RES-ALMENDRA");
        assertThat(almendra.cantidad()).isEqualByComparingTo("80");
        assertThat(almendra.ingresoCents()).isEqualTo(8_000_000L);
        assertThat(almendra.costoCents()).isEqualTo(4_800_000L);
        assertThat(almendra.margenCents()).isEqualTo(3_200_000L);

        ReportesService.ProductoVendido borde = resumen.principales().get(2);
        assertThat(borde.sku()).isEqualTo("RES-BORDE");
        assertThat(borde.cantidad()).isEqualByComparingTo("2");
        assertThat(borde.ingresoCents()).isEqualTo(50_000L);
        assertThat(borde.costoCents()).isEqualTo(20_000L);
        assertThat(borde.margenCents()).isEqualTo(30_000L);

        assertThat(resumen.principales()).allSatisfy(producto ->
            assertThat(producto.costoCents() + producto.margenCents())
                .as("costo + margen = ingreso de " + producto.sku())
                .isEqualTo(producto.ingresoCents()));
    }

    @Test @WithMockUser(username = "admin", roles = "ADMIN")
    @DisplayName("conciliar usa una consulta agregada y no crece con el historial")
    void conciliacionUsaUnaConsultaAgregada() {
        int lotesSembrados = 50;
        int movimientosIniciales = 4;
        int movimientosExtra = 200;
        int descuadreConocido = 3;

        new TransactionTemplate(tm).executeWithoutResult(tx -> {
            limpiarTodo();

            Location sala = new Location();
            sala.name = "Sala de conciliación";
            sala.description = "Historial grande para medir la conciliación";
            locations.save(sala);

            Product producto = producto("CONC-PERF", "Producto de conciliación", "1000");
            products.save(producto);

            List<Lot> lotes = new ArrayList<>();
            for (int i = 0; i < lotesSembrados; i++) {
                Lot lote = new Lot();
                lote.product = producto;
                lote.location = sala;
                lote.code = "CONC-" + i;
                lote.quantity = new BigDecimal(movimientosIniciales);
                lote.unitCost = new BigDecimal("500");
                lote.receivedOn = clock.today();
                lote.quality = "APTO";
                lotes.add(lote);
            }
            lots.saveAll(lotes);

            List<Movement> historial = new ArrayList<>();
            for (Lot lote : lotes) {
                for (int j = 0; j < movimientosIniciales; j++) {
                    historial.add(movimiento(lote, clock.now().minusMinutes(j)));
                }
            }
            // Un descuadre conocido de 3 kg para comprobar que la agregación sigue
            // reportando el detalle con el mismo formato del reporte.
            lotes.get(0).quantity = new BigDecimal(movimientosIniciales + descuadreConocido);
            movements.saveAll(historial);
        });

        MedicionConciliacion chico = medirConciliacion();

        new TransactionTemplate(tm).executeWithoutResult(tx -> {
            List<Lot> lotes = lots.findAll();
            List<Movement> historial = new ArrayList<>(lotes.size() * movimientosExtra);
            for (Lot lote : lotes) {
                lote.quantity = lote.quantity.add(new BigDecimal(movimientosExtra));
                for (int j = 0; j < movimientosExtra; j++) {
                    historial.add(movimiento(lote, clock.now().minusMinutes(j)));
                }
            }
            lots.saveAll(lotes);
            movements.saveAll(historial);
        });

        MedicionConciliacion grande = medirConciliacion();
        long movimientosGrande = (long) lotesSembrados * (movimientosIniciales + movimientosExtra);
        System.out.println("PERF|conciliar|consultas=" + grande.consultas()
            + "|lotes=" + lotesSembrados + "|movimientos=" + movimientosGrande);

        assertThat(chico.consultas())
            .as("consultas SQL de la conciliación con historial chico")
            .isLessThanOrEqualTo(3);
        assertThat(grande.consultas())
            .as("consultas SQL de la conciliación con historial grande")
            .isLessThanOrEqualTo(3);
        assertThat(grande.consultas())
            .as("el número de consultas no crece con el historial")
            .isEqualTo(chico.consultas());

        ReportesService.Conciliacion conciliacion = grande.conciliacion();
        assertThat(conciliacion.lotesRevisados()).isEqualTo(lotesSembrados);
        assertThat(conciliacion.movimientosRevisados()).isEqualTo(movimientosGrande);
        assertThat(conciliacion.cantidadDiscrepancias()).isEqualTo(1);
        assertThat(conciliacion.discrepancias().get(0).codigo()).isEqualTo("CONC-0");
        assertThat(conciliacion.discrepancias().get(0).cantidadLote())
            .isEqualByComparingTo(Integer.toString(movimientosIniciales + movimientosExtra + descuadreConocido));
        assertThat(conciliacion.discrepancias().get(0).sumaMovimientos())
            .isEqualByComparingTo(Integer.toString(movimientosIniciales + movimientosExtra));
        assertThat(conciliacion.discrepancias().get(0).diferencia())
            .isEqualByComparingTo(Integer.toString(descuadreConocido));
        assertThat(conciliacion.discrepancias().get(0).movimientos())
            .isEqualTo(movimientosIniciales + movimientosExtra);
        assertThat(conciliacion.diferenciaTotalAbsoluta()).isEqualByComparingTo("3");
    }

    /** Ejecuta la conciliación con estadísticas limpias y devuelve el conteo de SQL. */
    private MedicionConciliacion medirConciliacion() {
        Statistics stats = sessionFactory.getStatistics();
        stats.setStatisticsEnabled(true);
        reportes.conciliar(); // calienta la consulta; no se cuenta.
        stats.clear();
        long inicio = System.nanoTime();
        ReportesService.Conciliacion conciliacion = reportes.conciliar();
        long ms = (System.nanoTime() - inicio) / 1_000_000;
        System.out.println("PERF|conciliar|consultas=" + stats.getPrepareStatementCount()
            + "|ms=" + ms);
        return new MedicionConciliacion(conciliacion, stats.getPrepareStatementCount());
    }

    private void limpiarTodo() {
        movements.deleteAllInBatch();
        lines.deleteAllInBatch();
        sales.deleteAllInBatch();
        lots.deleteAllInBatch();
        products.deleteAllInBatch();
        locations.deleteAllInBatch();
        suppliers.deleteAllInBatch();
    }

    private static Movement movimiento(Lot lote, LocalDateTime fecha) {
        Movement movimiento = new Movement();
        movimiento.lot = lote;
        movimiento.createdAt = fecha;
        movimiento.kind = "AJUSTE";
        movimiento.quantity = BigDecimal.ONE;
        movimiento.actor = "admin";
        movimiento.reason = "Historial de conciliación";
        return movimiento;
    }

    private record MedicionConciliacion(ReportesService.Conciliacion conciliacion, long consultas) {
    }

    @Test @WithMockUser(username = "admin", roles = "ADMIN")
    void paginacionExponePaginaYSoloCargaLaPagina() throws Exception {
        InventoryQueries.Pagina<?> ventas = paginaDe("/ventas", "2", "5");
        org.assertj.core.api.Assertions.assertThat(ventas.page()).isEqualTo(2);
        org.assertj.core.api.Assertions.assertThat(ventas.size()).isEqualTo(5);
        org.assertj.core.api.Assertions.assertThat(ventas.items()).hasSize(5);
        org.assertj.core.api.Assertions.assertThat(ventas.total()).isEqualTo(VENTAS);
        org.assertj.core.api.Assertions.assertThat(ventas.totalPages()).isEqualTo((VENTAS + 4) / 5);

        InventoryQueries.Pagina<?> movimientos = paginaDe("/movimientos", "1", "7");
        org.assertj.core.api.Assertions.assertThat(movimientos.items()).hasSize(7);
        org.assertj.core.api.Assertions.assertThat(movimientos.total()).isEqualTo(MOVIMIENTOS);

        InventoryQueries.Pagina<?> productos = paginaDe("/productos", "1", "4");
        org.assertj.core.api.Assertions.assertThat(productos.items()).hasSize(4);
        org.assertj.core.api.Assertions.assertThat(productos.size()).isEqualTo(4);

        InventoryQueries.Pagina<?> bodega = paginaDe("/bodega", "1", "6");
        org.assertj.core.api.Assertions.assertThat(bodega.items()).hasSize(6);
        org.assertj.core.api.Assertions.assertThat(bodega.size()).isEqualTo(6);
    }

    @Test
    void filtrosDeListadoYValidacionDePagina() {
        org.assertj.core.api.Assertions.assertThat(queries.stock("Sala","","")).hasSize(18)
            .allMatch(r -> r.product().active);
        org.assertj.core.api.Assertions.assertThat(queries.stock("","","ARCHIVADO")).hasSize(2)
            .allMatch(r -> !r.product().active);
        org.assertj.core.api.Assertions.assertThat(queries.stock("","","NORMAL")).hasSize(18);
        org.assertj.core.api.Assertions.assertThat(queries.stock("","","BAJO")).isEmpty();

        InventoryQueries.Pagina<InventoryQueries.StockRow> productos = queries.productos(1,5,"Sala","","");
        org.assertj.core.api.Assertions.assertThat(productos.total()).isEqualTo(18);
        org.assertj.core.api.Assertions.assertThat(productos.items()).hasSize(5);

        InventoryQueries.Pagina<InventoryQueries.StockRow> archivados = queries.productos(1,5,"","","ARCHIVADO");
        org.assertj.core.api.Assertions.assertThat(archivados.total()).isEqualTo(2);

        InventoryQueries.Pagina<Movement> historial = queries.movimientos(1,5,"Medición","ENTRADA");
        org.assertj.core.api.Assertions.assertThat(historial.total()).isEqualTo(100);
        org.assertj.core.api.Assertions.assertThat(historial.items()).allMatch(m -> "ENTRADA".equals(m.kind));

        InventoryQueries.Pagina<Lot> bodega = queries.lotes(1,5,null,"LOTE-1");
        org.assertj.core.api.Assertions.assertThat(bodega.total()).isEqualTo(33);

        InventoryQueries.Pagina<Sale> ventas = queries.ventas(0,999);
        org.assertj.core.api.Assertions.assertThat(ventas.page()).isEqualTo(1);
        org.assertj.core.api.Assertions.assertThat(ventas.size()).isEqualTo(100);
        org.assertj.core.api.Assertions.assertThat(ventas.items()).hasSize(100);
        org.assertj.core.api.Assertions.assertThat(ventas.total()).isEqualTo(VENTAS);
    }

    private static Product producto(String sku, String nombre, String precio) {
        Product producto = new Product();
        producto.sku = sku; producto.name = nombre; producto.category = "Frutos secos";
        producto.unit = "kg"; producto.minimumStock = BigDecimal.ZERO;
        producto.salePrice = new BigDecimal(precio); producto.active = true;
        return producto;
    }

    private static Lot lote(Product producto, Location ubicacion, String codigo, String costo) {
        Lot lote = new Lot();
        lote.product = producto; lote.location = ubicacion; lote.code = codigo;
        lote.quantity = new BigDecimal("100"); lote.unitCost = new BigDecimal(costo);
        lote.receivedOn = LocalDate.now(); lote.expiresOn = LocalDate.now().plusDays(30);
        lote.quality = "APTO";
        return lote;
    }

    private static Sale venta(LocalDateTime fecha, BigDecimal total) {
        Sale venta = new Sale();
        venta.createdAt = fecha; venta.actor = "admin"; venta.paymentMethod = "EFECTIVO";
        venta.total = total; venta.cancelled = false;
        return venta;
    }

    private static SaleLine linea(Sale venta, Lot lote, String cantidad, String precio, String subtotal) {
        SaleLine linea = new SaleLine();
        linea.sale = venta; linea.lot = lote; linea.quantity = new BigDecimal(cantidad);
        linea.unitPrice = new BigDecimal(precio); linea.subtotal = new BigDecimal(subtotal);
        return linea;
    }

    private void sembrarVentaDeBorde(Lot lote, LocalDateTime fecha, String total) {
        Sale venta = venta(fecha, new BigDecimal(total));
        sales.save(venta);
        lines.save(linea(venta, lote, "1", total, total));
    }

    private InventoryQueries.Pagina<?> paginaDe(String path, String page, String size) throws Exception {
        var resultado = mvc.perform(get(path).param("page", page).param("size", size))
            .andExpect(status().isOk())
            .andReturn();
        return (InventoryQueries.Pagina<?>) resultado.getModelAndView().getModel().get("pagina");
    }
}

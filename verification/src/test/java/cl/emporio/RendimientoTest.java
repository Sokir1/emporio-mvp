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

    private InventoryQueries.Pagina<?> paginaDe(String path, String page, String size) throws Exception {
        var resultado = mvc.perform(get(path).param("page", page).param("size", size))
            .andExpect(status().isOk())
            .andReturn();
        return (InventoryQueries.Pagina<?>) resultado.getModelAndView().getModel().get("pagina");
    }
}

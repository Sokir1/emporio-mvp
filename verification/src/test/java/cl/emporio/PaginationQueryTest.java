package cl.emporio;

import cl.emporio.model.Lot;
import cl.emporio.model.Movement;
import cl.emporio.model.Product;
import cl.emporio.model.Sale;
import cl.emporio.service.InventoryQueries;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Límites de página y filtros combinados de las consultas paginadas.
 * Se ejecuta sobre H2: las consultas son las mismas JPQL que usa MariaDB.
 */
@DisplayName("Paginación y filtros en SQL")
class PaginationQueryTest extends DomainTestSupport {

    @Test
    @DisplayName("Ventas: página 0, página fuera de rango y filtros por estado, pago, texto y fecha")
    void ventasPaginaYFiltros() {
        LocalDate hoy = clock.today();
        LocalDateTime mediodia = hoy.atTime(12, 0);
        LocalDateTime ayer = hoy.minusDays(1).atTime(12, 0);
        List<Sale> creadas = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            creadas.add(venta(i % 2 == 0 ? "ana" : "beto", i % 2 == 0 ? "EFECTIVO" : "TARJETA",
                false, mediodia));
        }
        for (int i = 0; i < 5; i++) {
            creadas.add(venta("carla", "EFECTIVO", true, ayer));
        }

        InventoryQueries.Pagina<Sale> primera = consultaVentas(1, 10, "", "", "", null, null, null);
        assertThat(primera.page()).isEqualTo(1);
        assertThat(primera.size()).isEqualTo(10);
        assertThat(primera.items()).hasSize(10);
        assertThat(primera.total()).isEqualTo(25);
        assertThat(primera.totalPages()).isEqualTo(3);
        assertThat(primera.hayAnterior()).isFalse();
        assertThat(primera.haySiguiente()).isTrue();
        assertThat(primera.desde()).isEqualTo(1);
        assertThat(primera.hasta()).isEqualTo(10);
        assertThat(primera.items()).extracting(s -> s.id)
            .isSortedAccordingTo(java.util.Comparator.reverseOrder());

        // page=0 se normaliza a la primera página; page=99 cae en la última real.
        assertThat(consultaVentas(0, 10, "", "", "", null, null, null).page()).isEqualTo(1);
        InventoryQueries.Pagina<Sale> ultima = consultaVentas(99, 10, "", "", "", null, null, null);
        assertThat(ultima.page()).isEqualTo(3);
        assertThat(ultima.items()).hasSize(5);
        assertThat(ultima.haySiguiente()).isFalse();
        assertThat(ultima.hasta()).isEqualTo(25);

        // Tamaños fuera de rango: 0 usa 20 y 999 se limita a 100.
        assertThat(consultaVentas(1, 0, "", "", "", null, null, null).size()).isEqualTo(20);
        InventoryQueries.Pagina<Sale> grande = consultaVentas(1, 999, "", "", "", null, null, null);
        assertThat(grande.size()).isEqualTo(100);
        assertThat(grande.items()).hasSize(25);

        assertThat(consultaVentas(1, 20, "", "ANULADA", "", null, null, null).total()).isEqualTo(5);
        assertThat(consultaVentas(1, 20, "", "REGISTRADA", "", null, null, null).total()).isEqualTo(20);
        assertThat(consultaVentas(1, 20, "", "", "TARJETA", null, null, null).total()).isEqualTo(10);
        assertThat(consultaVentas(1, 20, "ana", "", "", null, null, null).total()).isEqualTo(10);
        assertThat(consultaVentas(1, 20, "carla", "", "", null, null, null).total()).isEqualTo(5);

        // La búsqueda también reconoce el número exacto de venta.
        Long id = creadas.get(creadas.size() - 1).id;
        assertThat(consultaVentas(1, 20, String.valueOf(id), "", "", null, null, null).total()).isEqualTo(1);
        assertThat(consultaVentas(1, 20, "999999", "", "", null, null, null).total()).isZero();

        assertThat(consultaVentas(1, 20, "", "", "", hoy, null, null).total()).isEqualTo(20);
        assertThat(consultaVentas(1, 20, "", "", "", null, hoy.minusDays(1), null).total()).isEqualTo(5);
        assertThat(consultaVentas(1, 20, "", "ANULADA", "", ayer.toLocalDate(), ayer.toLocalDate(), null).total())
            .isEqualTo(5);
        assertThat(consultaVentas(1, 20, "", "REGISTRADA", "", hoy, hoy, "total").items())
            .extracting(s -> s.actor).containsOnly("ana", "beto");
    }

    @Test
    @DisplayName("Ventas: un texto numérico busca el número exacto y no un actor que lo contiene")
    void busquedaNumericaDeVentasEsExacta() {
        LocalDateTime mediodia = clock.today().atTime(12, 0);
        Sale objetivo = venta("ana", "EFECTIVO", false, mediodia);
        // Un actor que contiene el número de otra venta no debe aparecer al buscar ese número.
        Sale parecida = venta("cajera" + objetivo.id, "EFECTIVO", false, mediodia);
        assertThat(parecida.id).isNotEqualTo(objetivo.id);

        InventoryQueries.Pagina<Sale> porNumero =
            consultaVentas(1, 20, String.valueOf(objetivo.id), "", "", null, null, null);
        assertThat(porNumero.total()).isEqualTo(1);
        assertThat(porNumero.items()).extracting(s -> s.id).containsExactly(objetivo.id);

        // El texto no numérico sigue buscando por responsable y medio de pago.
        assertThat(consultaVentas(1, 20, "cajera", "", "", null, null, null).total()).isEqualTo(1);
        // Un número sin venta asociada no encuentra nada, aunque un actor use esos dígitos.
        assertThat(consultaVentas(1, 20, "999999", "", "", null, null, null).total()).isZero();
    }

    @Test
    @DisplayName("Movimientos e historial de producto: filtros combinados y última página")
    void movimientosEHistorialDeProducto() {
        LocalDate hoy = clock.today();
        LocalDateTime mediodia = hoy.atTime(12, 0);
        Lot lote = factory.receipt(product, front, "MOV-LOTE", "500", (LocalDate) null);
        for (int i = 0; i < 12; i++) {
            movimiento(lote, "VENTA", "cajera", "Venta de prueba", mediodia.minusMinutes(i));
        }
        for (int i = 0; i < 8; i++) {
            movimiento(lote, "AJUSTE", "admin", "Merma identificada", hoy.minusDays(1).atTime(12, 0));
        }

        // 21 = 20 movimientos creados + la ENTRADA del recibo.
        assertThat(consultaMovimientos(1, 20, "", "", null, null, null).total()).isEqualTo(21);
        assertThat(consultaMovimientos(1, 20, "", "VENTA", null, null, null).total()).isEqualTo(12);
        assertThat(consultaMovimientos(1, 20, "cajera", "", null, null, null).total()).isEqualTo(12);
        assertThat(consultaMovimientos(1, 20, "Merma", "AJUSTE", null, null, null).total()).isEqualTo(8);
        assertThat(consultaMovimientos(1, 20, "", "", hoy, hoy, null).total()).isEqualTo(13);
        assertThat(consultaMovimientos(1, 20, "", "", null, hoy.minusDays(1), null).total()).isEqualTo(8);
        assertThat(consultaMovimientos(1, 20, "cajera", "VENTA", hoy, hoy, null).total()).isEqualTo(12);

        InventoryQueries.Pagina<Movement> fuera = consultaMovimientos(99, 5, "", "", null, null, null);
        assertThat(fuera.page()).isEqualTo(5);
        assertThat(fuera.totalPages()).isEqualTo(5);
        assertThat(fuera.items()).hasSize(1);
        assertThat(fuera.haySiguiente()).isFalse();

        InventoryQueries.Pagina<Movement> historial = queries.historialProducto(
            1, 5, product.id, "", "VENTA", null, null, null);
        assertThat(historial.total()).isEqualTo(12);
        assertThat(historial.items()).hasSize(5).allMatch(m -> "VENTA".equals(m.kind));

        // Otro producto no contamina el historial filtrado en SQL.
        Product otro = factory.product("OTRO", "unidad");
        Lot loteOtro = factory.receipt(otro, front, "OTRO-LOTE", "5", (LocalDate) null);
        movimiento(loteOtro, "CALIDAD", "admin", "Revisión", mediodia);
        assertThat(queries.historialProducto(1, 20, otro.id, "", "", null, null, null).total()).isEqualTo(2);
        assertThat(queries.historialProducto(1, 20, product.id, "", "", null, null, null).total()).isEqualTo(21);
        assertThat(queries.historialProducto(1, 20, product.id, "", "AJUSTE", null, null, null).total()).isEqualTo(8);
        assertThat(queries.historialProducto(1, 20, product.id, "", "", hoy, hoy, null).total()).isEqualTo(13);

        InventoryQueries.Pagina<Movement> historialFuera = queries.historialProducto(
            99, 5, product.id, "", "", null, null, null);
        assertThat(historialFuera.page()).isEqualTo(5);
        assertThat(historialFuera.items()).hasSize(1);
    }

    @Test
    @DisplayName("Bodega: filtros por calidad, vencimiento, ubicación y texto")
    void bodegaFiltros() {
        LocalDate hoy = clock.today();
        lot("APTO-FUTURO-1", front, "APTO", "3", hoy.plusDays(5));
        lot("APTO-FUTURO-2", front, "APTO", "2", hoy.plusDays(10));
        lot("APTO-FUTURO-3", front, "APTO", "1", hoy.plusDays(14));
        lot("RETENIDO-1", back, "RETENIDO", "4", hoy.plusDays(30));
        lot("RETENIDO-2", back, "RETENIDO", "1", hoy.plusDays(60));
        lot("VENCIDO", front, "APTO", "2", hoy.minusDays(2));
        lot("SIN-FECHA", front, "APTO", "2", null);
        lot("CERO-EXISTENCIAS", front, "APTO", "0", hoy.plusDays(30));

        assertThat(consultaBodega(1, 20, null, "", "", "", null).total()).isEqualTo(7);
        assertThat(consultaBodega(1, 20, null, "", "APTO", "", null).total()).isEqualTo(5);
        assertThat(consultaBodega(1, 20, null, "", "RETENIDO", "", null).total()).isEqualTo(2);
        assertThat(consultaBodega(1, 20, null, "", "", "VENCIDOS", null).total()).isEqualTo(1);
        assertThat(consultaBodega(1, 20, null, "", "", "POR_VENCER", null).total()).isEqualTo(3);
        assertThat(consultaBodega(1, 20, null, "", "", "SIN_FECHA", null).total()).isEqualTo(1);
        assertThat(consultaBodega(1, 20, back.id, "", "", "", null).total()).isEqualTo(2);
        assertThat(consultaBodega(1, 20, null, "SIN-FECHA", "", "", null).total()).isEqualTo(1);
        assertThat(consultaBodega(1, 20, back.id, "", "RETENIDO", "POR_VENCER", null).total()).isEqualTo(0);

        InventoryQueries.Pagina<Lot> pagina = consultaBodega(1, 3, null, "", "", "", null);
        assertThat(pagina.total()).isEqualTo(7);
        assertThat(pagina.totalPages()).isEqualTo(3);
        assertThat(pagina.items()).hasSize(3);

        InventoryQueries.Pagina<Lot> ultima = consultaBodega(99, 3, null, "", "", "", null);
        assertThat(ultima.page()).isEqualTo(3);
        assertThat(ultima.items()).hasSize(1);
        assertThat(ultima.haySiguiente()).isFalse();

        InventoryQueries.Pagina<Lot> grande = consultaBodega(1, 999, null, "", "", "", null);
        assertThat(grande.size()).isEqualTo(100);
        assertThat(grande.items()).hasSize(7);
    }

    @Test
    @DisplayName("Sin resultados, una página absurda se sirve como 1 de 1 y vacía en todos los listados")
    void paginaFueraDeRangoSinResultados() {
        // Con el catálogo sembrado, una página fuera de rango sigue siendo la
        // última real con contenido (no se altera el comportamiento actual).
        InventoryQueries.Pagina<InventoryQueries.StockRow> catalogo =
            queries.productos(99, 20, "", "", "", null);
        assertThat(catalogo.page()).isEqualTo(1);
        assertThat(catalogo.totalPages()).isEqualTo(1);
        assertThat(catalogo.items()).hasSize(1);

        // La base está limpia: no hay ventas, movimientos ni lotes, y la
        // búsqueda no coincide con el producto sembrado. Sin resultados la
        // única página real es la 1, aunque se pida la 99.
        assertPaginaUnicaVacia(consultaVentas(99, 20, "sin-coincidencias", "", "", null, null, null));
        assertPaginaUnicaVacia(consultaMovimientos(99, 20, "", "", null, null, null));
        assertPaginaUnicaVacia(consultaMovimientos(99, 20, "sin-coincidencias", "VENTA", null, null, null));
        assertPaginaUnicaVacia(queries.historialProducto(99, 20, product.id, "sin-coincidencias", "",
            null, null, null));
        assertPaginaUnicaVacia(queries.productos(99, 20, "sin-coincidencias", "", "", null));
        assertPaginaUnicaVacia(consultaBodega(99, 20, null, "", "", "", null));
        assertPaginaUnicaVacia(consultaBodega(99, 20, null, "sin-coincidencias", "", "", null));
    }

    private void assertPaginaUnicaVacia(InventoryQueries.Pagina<?> pagina) {
        assertThat(pagina.page()).isEqualTo(1);
        assertThat(pagina.size()).isEqualTo(20);
        assertThat(pagina.total()).isZero();
        assertThat(pagina.totalPages()).isEqualTo(1);
        assertThat(pagina.items()).isEmpty();
        assertThat(pagina.hayAnterior()).isFalse();
        assertThat(pagina.haySiguiente()).isFalse();
        assertThat(pagina.desde()).isZero();
        assertThat(pagina.hasta()).isZero();
    }

    private InventoryQueries.Pagina<Sale> consultaVentas(int page, int size, String q, String status,
            String payment, LocalDate desde, LocalDate hasta, String orden) {
        return queries.ventas(page, size, q, status, payment, desde, hasta, orden);
    }

    private InventoryQueries.Pagina<Movement> consultaMovimientos(int page, int size, String q, String kind,
            LocalDate desde, LocalDate hasta, String orden) {
        return queries.movimientos(page, size, q, kind, desde, hasta, orden);
    }

    private InventoryQueries.Pagina<Lot> consultaBodega(int page, int size, Long locationId, String q,
            String quality, String expiry, String orden) {
        return queries.lotes(page, size, locationId, q, quality, expiry, orden);
    }

    private Sale venta(String actor, String payment, boolean cancelled, LocalDateTime createdAt) {
        Sale sale = new Sale();
        sale.actor = actor;
        sale.paymentMethod = payment;
        sale.total = new BigDecimal("1000");
        sale.cancelled = cancelled;
        sale.createdAt = createdAt;
        if (cancelled) sale.cancellationReason = "Prueba de anulación";
        return sales.save(sale);
    }

    private Movement movimiento(Lot lot, String kind, String actor, String reason, LocalDateTime createdAt) {
        Movement movement = new Movement();
        movement.lot = lot;
        movement.kind = kind;
        movement.actor = actor;
        movement.reason = reason;
        movement.quantity = new BigDecimal("1.000");
        movement.createdAt = createdAt;
        return movements.save(movement);
    }

    private Lot lot(String code, cl.emporio.model.Location location, String quality, String quantity,
            LocalDate expiresOn) {
        Lot lot = new Lot();
        lot.product = product;
        lot.location = location;
        lot.code = code;
        lot.quantity = new BigDecimal(quantity);
        lot.unitCost = new BigDecimal("500");
        lot.receivedOn = hoy.minusDays(30);
        lot.expiresOn = expiresOn;
        lot.quality = quality;
        return lots.save(lot);
    }
}

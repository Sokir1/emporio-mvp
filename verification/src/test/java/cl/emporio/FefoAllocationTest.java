package cl.emporio;

import cl.emporio.model.Lot;
import cl.emporio.model.Product;
import cl.emporio.model.Sale;
import cl.emporio.model.SaleLine;
import cl.emporio.service.BusinessException;
import cl.emporio.service.InventoryService;
import cl.emporio.service.command.AdjustStockCommand;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("FEFO: consumo por vencimiento, exclusiones y reparto exacto")
class FefoAllocationTest extends DomainTestSupport {

    @Test
    @DisplayName("La venta consume primero el lote que vence antes aunque se haya recibido después")
    void ventaConsumePrimeroElLoteQueVenceAntesAunqueSeHayaRecibidoDespues() {
        Lot recibidoAntes = factory.receipt(product, front, "TARDIO", "5",
                hoy.minusDays(10), hoy.plusDays(30));
        Lot recibidoDespues = factory.receipt(product, front, "PRONTO", "2",
                hoy.minusDays(1), hoy.plusDays(5));

        Sale venta = factory.sell(front, product, "3");

        assertThat(lots.findById(recibidoDespues.id).orElseThrow().quantity).isEqualByComparingTo("0");
        assertThat(lots.findById(recibidoAntes.id).orElseThrow().quantity).isEqualByComparingTo("4");

        List<SaleLine> tramos = lines.findBySaleIdOrderByIdAsc(venta.id);
        assertThat(tramos).hasSize(2);
        assertThat(tramos.get(0).lot.id).isEqualTo(recibidoDespues.id);
        assertThat(tramos.get(0).quantity).isEqualByComparingTo("2");
        assertThat(tramos.get(1).lot.id).isEqualTo(recibidoAntes.id);
        assertThat(tramos.get(1).quantity).isEqualByComparingTo("1");
    }

    @Test
    @DisplayName("Lotes vencidos, retenidos o en cero quedan fuera del stock vendible")
    void lotesVencidosRetenidosYEnCeroQuedanFueraDelStockVendible() {
        Lot apto = factory.receipt(product, front, "APTO", "2", hoy.plusDays(10));
        Lot vencido = factory.receipt(product, front, "VENCIDO", "5", hoy.plusDays(2));
        Lot retenido = factory.receipt(product, front, "RETENIDO", "5", hoy.plusDays(10), "RETENIDO");
        Lot enCero = factory.receipt(product, front, "CERO", "1", hoy.plusDays(10));
        inventory.adjust(new AdjustStockCommand(enCero.id, BigDecimal.ZERO, "Merma total del lote", "admin"));
        vencido.expiresOn = hoy.minusDays(1);

        Sale venta = factory.sell(front, product, "2");

        assertThat(venta.total).isEqualByComparingTo("2002");
        assertThat(lots.findById(apto.id).orElseThrow().quantity).isEqualByComparingTo("0");
        assertThat(lots.findById(vencido.id).orElseThrow().quantity).isEqualByComparingTo("5");
        assertThat(lots.findById(retenido.id).orElseThrow().quantity).isEqualByComparingTo("5");
        assertThat(lots.findById(enCero.id).orElseThrow().quantity).isEqualByComparingTo("0");
        assertThat(queries.stock("ALM", "", "").get(0).available()).isEqualByComparingTo("0");
        assertThatThrownBy(() -> factory.sell(front, product, "1"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Stock insuficiente");
    }

    @Test
    @DisplayName("Una venta repartida en dos lotes conserva el total y la suma de subtotales")
    void ventaRepartidaEnDosLotesConservaTotalYSubtotales() {
        factory.receipt(product, front, "UNO", "1", hoy.plusDays(5));
        factory.receipt(product, front, "DOS", "1", hoy.plusDays(10));

        Sale venta = factory.sell(front, product, "1.5");

        List<SaleLine> tramos = lines.findBySaleIdOrderByIdAsc(venta.id);
        assertThat(tramos).hasSize(2);
        // 1.5 kg x 1001 = 1501.5, redondeado UNA sola vez a 1502.
        assertThat(venta.total).isEqualByComparingTo("1502");
        assertThat(tramos.get(0).subtotal).isEqualByComparingTo("1001");
        assertThat(tramos.get(1).subtotal).isEqualByComparingTo("501");
        assertThat(tramos.stream().map(l -> l.subtotal).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo(venta.total);
    }

    @Test
    @DisplayName("Una venta repartida en tres lotes no pierde el residuo de redondeo")
    void ventaRepartidaEnTresLotesNoPierdeElResiduoDeRedondeo() {
        factory.receipt(product, front, "A", "0.333", hoy.plusDays(3));
        factory.receipt(product, front, "B", "0.333", hoy.plusDays(4));
        factory.receipt(product, front, "C", "0.334", hoy.plusDays(5));

        Sale venta = factory.sell(front, product, "1");

        List<SaleLine> tramos = lines.findBySaleIdOrderByIdAsc(venta.id);
        assertThat(tramos).hasSize(3);
        assertThat(tramos).extracting(l -> l.subtotal)
                .containsExactly(new BigDecimal("333"), new BigDecimal("333"), new BigDecimal("335"));
        assertThat(venta.total).isEqualByComparingTo("1001");
        assertThat(tramos.stream().map(l -> l.subtotal).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo(venta.total);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("Si la venta supera el stock no quedan lotes, líneas ni movimientos a medias")
    void ventaQueSuperaElStockNoCambiaNingunLote() {
        Lot unico = factory.receipt(product, front, "UNICO", "2", hoy.plusDays(10));
        long ventasAntes = sales.count();
        long lineasAntes = lines.count();
        long movimientosAntes = movements.count();

        assertThatThrownBy(() -> factory.sell(front, product, "2.001"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Stock insuficiente");

        assertThat(lots.findById(unico.id).orElseThrow().quantity).isEqualByComparingTo("2");
        assertThat(sales.count()).isEqualTo(ventasAntes);
        assertThat(lines.count()).isEqualTo(lineasAntes);
        assertThat(movements.count()).isEqualTo(movimientosAntes);
    }

    @Test
    @DisplayName("El producto archivado no se puede vender")
    void ventaConProductoArchivadoFalla() {
        Product archivado = factory.product("ARCHIVADO", "kg");
        inventory.toggleProduct(archivado.id);

        assertThatThrownBy(() -> factory.sell(front, archivado, "1"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("archivado")
                .hasMessageContaining("Producto ARCHIVADO");
    }

    @Test
    @DisplayName("kg admite hasta tres decimales y unidad exige cantidades enteras")
    void cantidadesKgAdmitenTresDecimalesYUnidadSoloEnteros() {
        Product granel = factory.product("GRANEL", "kg");
        factory.receipt(granel, front, "KG", "1.234", hoy.plusDays(10));
        Sale venta = factory.sell(front, granel, "1.234");
        assertThat(venta.total).isEqualByComparingTo("1235");
        assertThat(lots.findByProductIdOrderByIdAsc(granel.id).get(0).quantity).isEqualByComparingTo("0");

        Product unidades = factory.product("UNIDADES", "unidad");
        factory.receipt(unidades, front, "UNI", "2", hoy.plusDays(10));
        assertThatThrownBy(() -> factory.sell(front, unidades, "1.5"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("cantidades enteras");
        assertThatThrownBy(() -> InventoryService.quantity(new BigDecimal("1.2345"), "kg", false))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("3 decimales");
    }
}

package cl.emporio;

import cl.emporio.model.Lot;
import cl.emporio.model.Movement;
import cl.emporio.model.Sale;
import cl.emporio.service.BusinessException;
import cl.emporio.service.command.CancelSaleCommand;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Anulación de ventas: restitución y trazabilidad")
class SaleCancellationTest extends DomainTestSupport {

    @Test
    @DisplayName("La anulación devuelve las cantidades a sus lotes originales y audita cada tramo")
    void anulacionDevuelveCantidadesALosLotesOriginales() {
        Lot primero = factory.receipt(product, front, "PRIMERO", "2", hoy.plusDays(5));
        Lot segundo = factory.receipt(product, front, "SEGUNDO", "3", hoy.plusDays(10));
        Sale venta = factory.sell(front, product, "3", "cajera");

        assertThat(lots.findById(primero.id).orElseThrow().quantity).isEqualByComparingTo("0");
        assertThat(lots.findById(segundo.id).orElseThrow().quantity).isEqualByComparingTo("2");

        inventory.cancelSale(new CancelSaleCommand(venta.id, "Error de digitación", "supervisor"));

        Sale anulada = sales.findById(venta.id).orElseThrow();
        assertThat(anulada.cancelled).isTrue();
        assertThat(anulada.cancellationReason).isEqualTo("Error de digitación");
        assertThat(lots.findById(primero.id).orElseThrow().quantity).isEqualByComparingTo("2");
        assertThat(lots.findById(segundo.id).orElseThrow().quantity).isEqualByComparingTo("3");
        assertThat(lots.findByProductIdOrderByIdAsc(product.id).stream()
                .map(l -> l.quantity).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo("5");

        List<Movement> anulaciones = movements.findByLotProductIdOrderByIdDesc(product.id).stream()
                .filter(m -> "ANULACIÓN".equals(m.kind))
                .toList();
        assertThat(anulaciones).hasSize(2);
        assertThat(anulaciones).extracting(m -> m.lot.id).containsExactlyInAnyOrder(primero.id, segundo.id);
        assertThat(anulaciones.stream().map(m -> m.quantity).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo("3");
        assertThat(anulaciones).allSatisfy(m -> {
            assertThat(m.actor).isEqualTo("supervisor");
            assertThat(m.reason).isEqualTo("Error de digitación");
            assertThat(m.sale.id).isEqualTo(venta.id);
        });
    }

    @Test
    @DisplayName("Anular dos veces la misma venta falla y no vuelve a sumar stock")
    void anularDosVecesFalla() {
        Lot lote = factory.receipt(product, front, "DEV", "3", (LocalDate) null);
        Sale venta = factory.sell(front, product, "1", "cajera");
        inventory.cancelSale(new CancelSaleCommand(venta.id, "Devolución del cliente", "supervisor"));

        assertThatThrownBy(() -> inventory.cancelSale(
                new CancelSaleCommand(venta.id, "Devolución del cliente", "supervisor")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("ya está anulada");
        assertThat(lots.findById(lote.id).orElseThrow().quantity).isEqualByComparingTo("3");
        assertThat(movements.findByLotProductIdOrderByIdDesc(product.id).stream()
                .filter(m -> "ANULACIÓN".equals(m.kind)))
                .hasSize(1);
    }

    @Test
    @DisplayName("Anular exige un motivo y, si falta, no toca los lotes")
    void anularExigeMotivo() {
        Lot lote = factory.receipt(product, front, "MOTIVO", "2", hoy.plusDays(5));
        Sale venta = factory.sell(front, product, "1", "cajera");

        assertThatThrownBy(() -> inventory.cancelSale(
                new CancelSaleCommand(venta.id, "   ", "supervisor")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Motivo de anulación");

        assertThat(sales.findById(venta.id).orElseThrow().cancelled).isFalse();
        assertThat(lots.findById(lote.id).orElseThrow().quantity).isEqualByComparingTo("1");
        assertThat(movements.findByLotProductIdOrderByIdDesc(product.id).stream()
                .filter(m -> "ANULACIÓN".equals(m.kind)))
                .isEmpty();
    }
}

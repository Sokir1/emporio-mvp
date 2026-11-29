package cl.emporio;

import cl.emporio.model.Lot;
import cl.emporio.model.Movement;
import cl.emporio.service.BusinessException;
import cl.emporio.service.command.AdjustStockCommand;
import cl.emporio.service.command.QualityChangeCommand;
import cl.emporio.service.command.ReceiveLotCommand;
import cl.emporio.service.command.TransferCommand;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Bodega: recepción, traslado, ajuste y calidad")
class StockOperationsTest extends DomainTestSupport {

    @Test
    @DisplayName("La recepción rechaza vencimiento pasado y fecha de recepción futura")
    void recepcionRechazaVencimientoPasadoYRecepcionFutura() {
        ReceiveLotCommand vencido = factory.receiptCommand(product, front, "VENCIDO", "1", hoy.minusDays(1));
        assertThatThrownBy(() -> inventory.receive(vencido))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("vencido");

        ReceiveLotCommand futuro = factory.receiptCommand(product, front, null, "FUTURO", "1",
            hoy.plusDays(1), hoy.plusDays(5), "APTO", "Recepción FUTURO");
        assertThatThrownBy(() -> inventory.receive(futuro))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("no puede ser futura");

        ReceiveLotCommand incoherente = factory.receiptCommand(product, front, null, "INCOHERENTE", "1",
            hoy.minusDays(5), hoy.minusDays(3), "APTO", "Recepción INCOHERENTE");
        assertThatThrownBy(() -> inventory.receive(incoherente))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("anterior a su recepción");

        assertThat(lots.findByProductIdOrderByIdAsc(product.id)).isEmpty();
    }

    @Test
    @DisplayName("La recepción rechaza un estado de calidad fuera de APTO/RETENIDO")
    void recepcionRechazaCalidadInvalida() {
        ReceiveLotCommand form = factory.receiptCommand(product, front, null, "CALIDAD", "1",
            hoy, hoy.plusDays(5), "MOJADO", "Recepción CALIDAD");

        assertThatThrownBy(() -> inventory.receive(form))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Estado de calidad no válido");
        assertThat(lots.findByProductIdOrderByIdAsc(product.id)).isEmpty();
    }

    @Test
    @DisplayName("El traslado exige destino distinto y no supera el stock del lote")
    void trasladoRechazaMismoDestinoYStockInsuficiente() {
        Lot lote = factory.receipt(product, front, "TRAZA", "3", hoy.plusDays(10));

        assertThatThrownBy(() -> inventory.transfer(
                new TransferCommand(lote.id, front.id, new BigDecimal("1"), "Mover", "bodeguero")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("ubicación diferente");
        assertThatThrownBy(() -> inventory.transfer(
                new TransferCommand(lote.id, back.id, new BigDecimal("3.001"), "Mover", "bodeguero")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("No hay suficiente stock");

        assertThat(lots.findById(lote.id).orElseThrow().quantity).isEqualByComparingTo("3");
        assertThat(lots.findByProductIdOrderByIdAsc(product.id)).hasSize(1);
    }

    @Test
    @DisplayName("El traslado genera salida y entrada, conserva trazabilidad y mantiene el total")
    void trasladoGeneraSalidaYEntradaYConservaTrazabilidad() {
        ReceiveLotCommand form = factory.receiptCommand(product, front, supplier.id, "TRAZA", "5",
            hoy, hoy.plusDays(10), "APTO", "Recepción TRAZA");
        Lot origen = inventory.receive(form);

        inventory.transfer(new TransferCommand(origen.id, back.id, new BigDecimal("2"),
            "Reorganizar bodega", "bodeguero"));

        List<Lot> lotes = lots.findByProductIdOrderByIdAsc(product.id);
        assertThat(lotes).hasSize(2);
        Lot restante = lotes.get(0);
        Lot trasladado = lotes.get(1);
        assertThat(restante.id).isEqualTo(origen.id);
        assertThat(restante.quantity).isEqualByComparingTo("3");
        assertThat(restante.location.id).isEqualTo(front.id);
        assertThat(trasladado.location.id).isEqualTo(back.id);
        assertThat(trasladado.code).isEqualTo("TRAZA");
        assertThat(trasladado.expiresOn).isEqualTo(origen.expiresOn);
        assertThat(trasladado.unitCost).isEqualByComparingTo("500");
        assertThat(trasladado.supplier.id).isEqualTo(supplier.id);
        assertThat(lotes.stream().map(l -> l.quantity).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo("5");

        List<Movement> movimientos = movements.findByLotProductIdOrderByIdDesc(product.id);
        assertThat(movimientos).hasSize(3);
        List<Movement> traslados = movimientos.stream()
                .filter(m -> m.kind.startsWith("TRASLADO"))
                .toList();
        assertThat(traslados).hasSize(2);
        assertThat(traslados).extracting(m -> m.kind)
                .containsExactlyInAnyOrder("TRASLADO SALIDA", "TRASLADO ENTRADA");

        Movement salida = traslados.stream().filter(m -> m.kind.endsWith("SALIDA")).findFirst().orElseThrow();
        Movement entrada = traslados.stream().filter(m -> m.kind.endsWith("ENTRADA")).findFirst().orElseThrow();
        assertThat(salida.quantity).isEqualByComparingTo("-2");
        assertThat(salida.lot.id).isEqualTo(origen.id);
        assertThat(salida.actor).isEqualTo("bodeguero");
        assertThat(salida.reason).isEqualTo("Reorganizar bodega");
        assertThat(entrada.quantity).isEqualByComparingTo("2");
        assertThat(entrada.lot.id).isEqualTo(trasladado.id);
        assertThat(entrada.actor).isEqualTo("bodeguero");
        assertThat(entrada.reason).isEqualTo("Reorganizar bodega");
    }

    @Test
    @DisplayName("El ajuste rechaza la cantidad igual y registra delta positivo y negativo")
    void ajusteRechazaCantidadIgualYRegistraDeltaPositivoYNegativo() {
        Lot lote = factory.receipt(product, front, "CONTEO", "10", hoy.plusDays(10));

        assertThatThrownBy(() -> inventory.adjust(new AdjustStockCommand(lote.id,
                new BigDecimal("10"), "Conteo sin diferencias", "bodeguero")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("coincide con el stock actual");

        inventory.adjust(new AdjustStockCommand(lote.id, new BigDecimal("8"), "Merma por humedad", "bodeguero"));
        assertThat(lots.findById(lote.id).orElseThrow().quantity).isEqualByComparingTo("8");
        Movement merma = movements.findByLotProductIdOrderByIdDesc(product.id).get(0);
        assertThat(merma.kind).isEqualTo("AJUSTE");
        assertThat(merma.quantity).isEqualByComparingTo("-2");
        assertThat(merma.actor).isEqualTo("bodeguero");
        assertThat(merma.reason).isEqualTo("Merma por humedad");

        inventory.adjust(new AdjustStockCommand(lote.id, new BigDecimal("8.5"), "Sobrante encontrado", "bodeguero"));
        assertThat(lots.findById(lote.id).orElseThrow().quantity).isEqualByComparingTo("8.5");
        Movement sobrante = movements.findByLotProductIdOrderByIdDesc(product.id).get(0);
        assertThat(sobrante.kind).isEqualTo("AJUSTE");
        assertThat(sobrante.quantity).isEqualByComparingTo("0.5");
        assertThat(sobrante.actor).isEqualTo("bodeguero");
        assertThat(sobrante.reason).isEqualTo("Sobrante encontrado");
    }

    @Test
    @DisplayName("Recepción y calidad dejan movimientos auditados con actor, motivo y tipo")
    void recepcionYCalidadDejanMovimientoAuditado() {
        ReceiveLotCommand form = new ReceiveLotCommand(product.id, front.id, null, "AUDIT",
            new BigDecimal("4"), new BigDecimal("500"), hoy, hoy.plusDays(10), "APTO",
            "Entrega de proveedor", "recepcionista");
        Lot lote = inventory.receive(form);

        Movement entrada = movements.findByLotProductIdOrderByIdDesc(product.id).get(0);
        assertThat(entrada.kind).isEqualTo("ENTRADA");
        assertThat(entrada.quantity).isEqualByComparingTo("4");
        assertThat(entrada.actor).isEqualTo("recepcionista");
        assertThat(entrada.reason).isEqualTo("Entrega de proveedor");

        inventory.quality(new QualityChangeCommand(lote.id, "RETENIDO", "Manchas visibles", "calidad"));
        Movement retencion = movements.findByLotProductIdOrderByIdDesc(product.id).get(0);
        assertThat(retencion.kind).isEqualTo("CALIDAD");
        assertThat(retencion.quantity).isEqualByComparingTo("0");
        assertThat(retencion.actor).isEqualTo("calidad");
        assertThat(retencion.reason).isEqualTo("Manchas visibles [RETENIDO]");
        assertThat(lots.findById(lote.id).orElseThrow().quality).isEqualTo("RETENIDO");
        assertThatThrownBy(() -> inventory.quality(
                new QualityChangeCommand(lote.id, "RETENIDO", "Repetir", "calidad")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("ya tiene ese estado");
    }
}

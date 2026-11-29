package cl.emporio;

import cl.emporio.model.Product;
import cl.emporio.service.BusinessException;
import cl.emporio.service.InventoryService;
import cl.emporio.service.command.ProductCommand;
import cl.emporio.service.command.ReceiveLotCommand;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Reglas de dinero y cantidades")
class MoneyAndQuantityTest extends DomainTestSupport {

    private ProductCommand commandConPrecio(String sku, BigDecimal precio) {
        return new ProductCommand(null, sku, "Producto " + sku, "Frutos secos", "kg",
            BigDecimal.ZERO, precio, "Producto de prueba");
    }

    private static ReceiveLotCommand conCantidad(ReceiveLotCommand base, BigDecimal cantidad) {
        return new ReceiveLotCommand(base.productId(), base.locationId(), base.supplierId(), base.code(),
            cantidad, base.unitCost(), base.receivedOn(), base.expiresOn(), base.quality(),
            base.reason(), base.actor());
    }

    @Test
    @DisplayName("El precio debe ser entero, no negativo y estar dentro del rango permitido")
    void precioDebeSerEnteroNoNegativoYEnRango() {
        assertThatThrownBy(() -> inventory.saveProduct(commandConPrecio("PRECIO-DEC", new BigDecimal("1500.50"))))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("monto entero");
        assertThatThrownBy(() -> inventory.saveProduct(commandConPrecio("PRECIO-NEG", new BigDecimal("-1"))))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("mayor o igual a cero");
        assertThatThrownBy(() -> inventory.saveProduct(commandConPrecio("PRECIO-MAX", new BigDecimal("1000000000000"))))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("monto entero");
        assertThat(products.findBySkuIgnoreCase("PRECIO-DEC")).isEmpty();
    }

    @Test
    @DisplayName("Un precio entero válido se guarda con escala cero")
    void precioValidoSeGuardaEntero() {
        Product creado = inventory.saveProduct(commandConPrecio("PRECIO-OK", new BigDecimal("9500")));
        assertThat(creado.salePrice).isEqualByComparingTo("9500");
        assertThat(creado.salePrice.scale()).isZero();
    }

    @Test
    @DisplayName("Cantidad negativa, cero no permitido y fuera de rango se rechazan")
    void cantidadNegativaCeroYFueraDeRangoSeRechazan() {
        assertThatThrownBy(() -> InventoryService.quantity(new BigDecimal("-0.001"), "kg", true))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("fuera de rango");
        assertThatThrownBy(() -> InventoryService.quantity(BigDecimal.ZERO, "kg", false))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("fuera de rango");
        assertThatThrownBy(() -> InventoryService.quantity(null, "kg", true))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("fuera de rango");
        assertThatThrownBy(() -> InventoryService.quantity(new BigDecimal("1000000000"), "kg", true))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("fuera de rango");
        assertThat(InventoryService.quantity(new BigDecimal("999999999.999"), "kg", true))
                .isEqualByComparingTo("999999999.999");
    }

    @Test
    @DisplayName("Más de tres decimales en kg y decimales en unidad se rechazan")
    void escalaYUnidadSeValidan() {
        assertThatThrownBy(() -> InventoryService.quantity(new BigDecimal("1.2345"), "kg", true))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("3 decimales");
        assertThatThrownBy(() -> InventoryService.quantity(new BigDecimal("1.5"), "unidad", true))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("cantidades enteras");
        assertThat(InventoryService.quantity(new BigDecimal("1.234"), "kg", true))
                .isEqualByComparingTo("1.234");
        assertThat(InventoryService.quantity(new BigDecimal("2.000"), "unidad", true))
                .isEqualByComparingTo("2");
    }

    @Test
    @DisplayName("La recepción aplica las reglas de cantidad y no persiste lotes inválidos")
    void recepcionAplicaReglasDeCantidad() {
        ReceiveLotCommand negativo = conCantidad(
            factory.receiptCommand(product, front, "NEG", "1", hoy.plusDays(5)), new BigDecimal("-1"));
        assertThatThrownBy(() -> inventory.receive(negativo))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("fuera de rango");

        ReceiveLotCommand escalas = conCantidad(
            factory.receiptCommand(product, front, "ESCALA", "1", hoy.plusDays(5)), new BigDecimal("1.2345"));
        assertThatThrownBy(() -> inventory.receive(escalas))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("3 decimales");

        Product unidades = factory.product("UNIDAD-PESO", "unidad");
        ReceiveLotCommand decimales = conCantidad(
            factory.receiptCommand(unidades, front, "DEC", "1", hoy.plusDays(5)), new BigDecimal("1.5"));
        assertThatThrownBy(() -> inventory.receive(decimales))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("cantidades enteras");

        assertThat(lots.findByProductIdOrderByIdAsc(product.id)).isEmpty();
        assertThat(lots.findByProductIdOrderByIdAsc(unidades.id)).isEmpty();
    }
}

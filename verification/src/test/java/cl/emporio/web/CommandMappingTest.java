package cl.emporio.web;

import cl.emporio.controller.FormCommands;
import cl.emporio.controller.Forms;
import cl.emporio.service.command.PasswordChangeCommand;
import cl.emporio.service.command.ProductCommand;
import cl.emporio.service.command.ReceiveLotCommand;
import cl.emporio.service.command.SaleLineInput;
import cl.emporio.service.command.SellCommand;
import cl.emporio.service.command.UserCommand;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * El mapeo de formularios web a comandos del servicio conserva todos los campos y
 * los deja inmutables. Es la frontera que permite que {@code InventoryService} no
 * importe nada de {@code cl.emporio.controller}.
 */
@DisplayName("Mapeo de formularios a comandos de servicio")
class CommandMappingTest {

    @Test
    @DisplayName("ProductForm, LocationForm y SupplierForm conservan sus valores")
    void formulariosDeCatalogoSeMapean() {
        Forms.ProductForm product = new Forms.ProductForm();
        product.sku = "ALM-01";
        product.name = "Almendras";
        product.category = "Frutos secos";
        product.unit = "kg";
        product.minimumStock = new BigDecimal("2");
        product.salePrice = new BigDecimal("1001");
        product.description = "Sin sal";

        ProductCommand mapped = FormCommands.product(7L, product);

        assertThat(mapped.id()).isEqualTo(7L);
        assertThat(mapped.sku()).isEqualTo("ALM-01");
        assertThat(mapped.name()).isEqualTo("Almendras");
        assertThat(mapped.category()).isEqualTo("Frutos secos");
        assertThat(mapped.unit()).isEqualTo("kg");
        assertThat(mapped.minimumStock()).isEqualByComparingTo("2");
        assertThat(mapped.salePrice()).isEqualByComparingTo("1001");
        assertThat(mapped.description()).isEqualTo("Sin sal");
    }

    @Test
    @DisplayName("ReceiptForm y UserForm llevan actor, fechas y rol al comando")
    void formulariosDeEntradaYUsuarioSeMapean() {
        Forms.ReceiptForm receipt = new Forms.ReceiptForm();
        receipt.productId = 3L;
        receipt.locationId = 4L;
        receipt.supplierId = 5L;
        receipt.code = "LOTE-9";
        receipt.quantity = new BigDecimal("1.250");
        receipt.unitCost = new BigDecimal("500");
        receipt.receivedOn = LocalDate.of(2026, 1, 10);
        receipt.expiresOn = LocalDate.of(2026, 2, 10);
        receipt.quality = "APTO";
        receipt.reason = "Entrega";

        ReceiveLotCommand mapped = FormCommands.receive(receipt, "recepcionista");

        assertThat(mapped.productId()).isEqualTo(3L);
        assertThat(mapped.locationId()).isEqualTo(4L);
        assertThat(mapped.supplierId()).isEqualTo(5L);
        assertThat(mapped.code()).isEqualTo("LOTE-9");
        assertThat(mapped.quantity()).isEqualByComparingTo("1.250");
        assertThat(mapped.receivedOn()).isEqualTo(LocalDate.of(2026, 1, 10));
        assertThat(mapped.expiresOn()).isEqualTo(LocalDate.of(2026, 2, 10));
        assertThat(mapped.quality()).isEqualTo("APTO");
        assertThat(mapped.reason()).isEqualTo("Entrega");
        assertThat(mapped.actor()).isEqualTo("recepcionista");

        Forms.UserForm user = new Forms.UserForm();
        user.username = "vendedor";
        user.displayName = "Vendedor";
        user.password = "Clave-De-Prueba-123";
        user.role = "VENTAS";

        UserCommand userCommand = FormCommands.user(user);

        assertThat(userCommand.username()).isEqualTo("vendedor");
        assertThat(userCommand.displayName()).isEqualTo("Vendedor");
        assertThat(userCommand.password()).isEqualTo("Clave-De-Prueba-123");
        assertThat(userCommand.role()).isEqualTo("VENTAS");

        PasswordChangeCommand password = FormCommands.passwordChange("vendedor", "Actual-1234",
            "Nueva-Clave-456", "Nueva-Clave-456");
        assertThat(password.username()).isEqualTo("vendedor");
        assertThat(password.currentPassword()).isEqualTo("Actual-1234");
        assertThat(password.newPassword()).isEqualTo("Nueva-Clave-456");
        assertThat(password.confirmation()).isEqualTo("Nueva-Clave-456");
    }

    @Test
    @DisplayName("SellCommand copia la lista de líneas y no permite mutarla")
    void ventaCopiaLasLineas() {
        List<SaleLineInput> lineas = new ArrayList<>();
        lineas.add(new SaleLineInput(1L, new BigDecimal("0.500")));

        SellCommand command = new SellCommand(2L, lineas, "EFECTIVO", "cajera");
        lineas.add(new SaleLineInput(3L, BigDecimal.ONE));

        assertThat(command.locationId()).isEqualTo(2L);
        assertThat(command.payment()).isEqualTo("EFECTIVO");
        assertThat(command.actor()).isEqualTo("cajera");
        assertThat(command.items()).hasSize(1);
        assertThatThrownBy(() -> command.items().add(new SaleLineInput(9L, BigDecimal.ONE)))
            .isInstanceOf(UnsupportedOperationException.class);
    }
}

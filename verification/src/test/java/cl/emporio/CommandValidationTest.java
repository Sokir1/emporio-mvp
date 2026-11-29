package cl.emporio;

import cl.emporio.service.BusinessException;
import cl.emporio.service.command.ProductCommand;
import cl.emporio.service.command.ReceiveLotCommand;
import cl.emporio.service.command.SaleLineInput;
import cl.emporio.service.command.SellCommand;
import cl.emporio.service.command.UserCommand;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Los comandos son records sin anotaciones de Jakarta Validation: el servicio sigue
 * siendo el dueño de las reglas de dominio y responde con {@code BusinessException}
 * (nunca con {@code NullPointerException}) ante campos obligatorios nulos.
 */
@DisplayName("Validación de dominio de los comandos")
class CommandValidationTest extends DomainTestSupport {

    @Test
    @DisplayName("Producto con categoría nula se rechaza como categoría no válida")
    void productoConCategoriaNula() {
        ProductCommand command = new ProductCommand(null, "CMD-01", "Producto", null, "kg",
            BigDecimal.ZERO, new BigDecimal("1000"), "");

        assertThatThrownBy(() -> inventory.saveProduct(command))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("Categoría o unidad no válida");
    }

    @Test
    @DisplayName("Recepción con calidad nula se rechaza como estado no válido")
    void recepcionConCalidadNula() {
        ReceiveLotCommand command = new ReceiveLotCommand(product.id, front.id, null, "CMD-LOTE",
            BigDecimal.ONE, BigDecimal.ZERO, hoy, hoy.plusDays(5), null, "Recepción", "admin");

        assertThatThrownBy(() -> inventory.receive(command))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("Estado de calidad no válido");
    }

    @Test
    @DisplayName("Venta con medio de pago nulo se rechaza como medio no válido")
    void ventaConPagoNulo() {
        SellCommand command = new SellCommand(front.id,
            List.of(new SaleLineInput(product.id, BigDecimal.ONE)), null, "admin");

        assertThatThrownBy(() -> inventory.sell(command))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("Medio de pago no válido");
    }

    @Test
    @DisplayName("Usuario con rol nulo se rechaza como rol no válido")
    void usuarioConRolNulo() {
        UserCommand command = new UserCommand("comando.nuevo", "Cuenta", "Clave-De-Prueba-123", null);

        assertThatThrownBy(() -> inventory.createUser(command))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("Rol no válido");
    }
}

package cl.emporio;

import cl.emporio.model.Product;
import cl.emporio.service.BusinessException;
import cl.emporio.service.command.ProductCommand;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Reglas de producto: SKU, catálogo, unidad y archivado")
class ProductRulesTest extends DomainTestSupport {

    private ProductCommand command(String sku, String unit, String category) {
        return new ProductCommand(null, sku, "Producto " + sku, category, unit,
            BigDecimal.ZERO, new BigDecimal("1001"), "Producto de prueba");
    }

    @Test
    @DisplayName("El SKU se normaliza a mayúsculas y rechaza caracteres no permitidos")
    void skuSeNormalizaAMayusculas() {
        Product creado = inventory.saveProduct(factory.productCommand("almendra-01", "kg"));
        assertThat(creado.sku).isEqualTo("ALMENDRA-01");
        assertThat(products.findBySkuIgnoreCase("almendra-01").orElseThrow().sku).isEqualTo("ALMENDRA-01");

        ProductCommand conEspacio = factory.productCommand("ALM END", "kg");
        assertThatThrownBy(() -> inventory.saveProduct(conEspacio))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("caracteres no permitidos");
    }

    @Test
    @DisplayName("El SKU duplicado se rechaza sin importar mayúsculas, pero editar el mismo producto se permite")
    void skuDuplicadoSeRechaza() {
        Product original = inventory.saveProduct(factory.productCommand("DUP-01", "kg"));
        assertThatThrownBy(() -> inventory.saveProduct(factory.productCommand("dup-01", "kg")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("ya está registrado");
        assertThat(products.findAll().stream().filter(p -> "DUP-01".equals(p.sku))).hasSize(1);

        Product editado = inventory.saveProduct(factory.withId(original.id,
            factory.productCommand("dup-01", "kg")));
        assertThat(editado.id).isEqualTo(original.id);
        assertThat(editado.sku).isEqualTo("DUP-01");
    }

    @Test
    @DisplayName("Categoría o unidad fuera del catálogo se rechazan")
    void categoriaOUnidadInvalidaSeRechaza() {
        ProductCommand categoria = command("CAT-INVALIDA", "kg", "Lácteos");
        assertThatThrownBy(() -> inventory.saveProduct(categoria))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Categoría o unidad no válida");

        ProductCommand unidad = factory.productCommand("UNI-INVALIDA", "litro");
        assertThatThrownBy(() -> inventory.saveProduct(unidad))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Categoría o unidad no válida");
    }

    @Test
    @DisplayName("No se puede cambiar la unidad de un producto que ya tiene lotes")
    void noPermiteCambiarUnidadConLotes() {
        Product queso = factory.product("QUESO", "kg", "Quesos", "5000");
        factory.receipt(queso, front, "QUESO-1", "2", hoy.plusDays(10));

        ProductCommand cambio = factory.withId(queso.id,
            factory.productCommand("QUESO", "unidad", "Quesos", "5000"));
        assertThatThrownBy(() -> inventory.saveProduct(cambio))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("No se puede cambiar la unidad");
        assertThat(products.findById(queso.id).orElseThrow().unit).isEqualTo("kg");
        assertThat(lots.findByProductIdOrderByIdAsc(queso.id)).hasSize(1);
    }

    @Test
    @DisplayName("Un producto con existencias no se archiva; uno sin stock sí")
    void toggleProductConStockNoArchiva() {
        Product conStock = factory.product("CON-STOCK", "kg");
        factory.receipt(conStock, front, "STOCK-1", "1", hoy.plusDays(10));
        assertThatThrownBy(() -> inventory.toggleProduct(conStock.id))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("todavía tiene existencias");
        assertThat(products.findById(conStock.id).orElseThrow().active).isTrue();

        Product vacio = factory.product("VACIO", "kg");
        inventory.toggleProduct(vacio.id);
        assertThat(products.findById(vacio.id).orElseThrow().active).isFalse();
    }
}

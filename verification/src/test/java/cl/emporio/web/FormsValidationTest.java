package cl.emporio.web;

import cl.emporio.controller.Forms;
import cl.emporio.model.Location;
import cl.emporio.model.Lot;
import cl.emporio.model.Product;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.test.context.support.WithMockUser;

import java.math.BigDecimal;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Validación de los formularios de la capa web. {@code Forms} no define un {@code SaleForm}:
 * la venta llega como parámetros sueltos y se valida en el controlador/servicio, por lo que
 * aquí se prueba también su respuesta HTTP ante datos inválidos.
 */
@DisplayName("Validación de formularios web")
@WithMockUser(username = "operador", roles = "ADMIN")
class FormsValidationTest extends WebTestSupport {

    @Autowired private Validator validator;

    private Product producto;
    private Location sala;
    private Lot lote;

    @BeforeEach
    void prepararDatos() {
        producto = producto("FOR-01", "Nueces", "kg", "0", "1000");
        sala = ubicacion("Sala de formularios");
        lote = recibir(producto, sala, "FOR-LOTE", "5", clock.today().plusDays(10));
    }

    @Test
    @DisplayName("ProductForm acumula violaciones en campos vacíos, largos y negativos")
    void productFormInvalido() {
        Forms.ProductForm form = new Forms.ProductForm();
        form.sku = "A".repeat(41);
        form.name = "";
        form.category = "Frutos secos";
        form.unit = "kg";
        form.minimumStock = new BigDecimal("-1");
        form.salePrice = new BigDecimal("-0.5");
        form.description = "x".repeat(501);

        Set<ConstraintViolation<Forms.ProductForm>> violaciones = validator.validate(form);

        assertThat(violaciones)
            .extracting(v -> v.getPropertyPath().toString())
            .contains("sku", "name", "minimumStock", "salePrice", "description");
    }

    @Test
    @DisplayName("ReceiptForm acumula violaciones en campos faltantes, largos y negativos")
    void receiptFormInvalido() {
        Forms.ReceiptForm form = new Forms.ReceiptForm();
        form.productId = null;
        form.locationId = null;
        form.code = "L".repeat(61);
        form.quantity = new BigDecimal("-1");
        form.unitCost = new BigDecimal("-1");
        form.receivedOn = null;
        form.reason = "r".repeat(251);

        Set<ConstraintViolation<Forms.ReceiptForm>> violaciones = validator.validate(form);

        assertThat(violaciones)
            .extracting(v -> v.getPropertyPath().toString())
            .contains("productId", "locationId", "code", "quantity", "unitCost", "receivedOn", "reason");
    }

    @Test
    @DisplayName("El formulario de producto con textos excesivos responde 200 con errores de campo")
    void productFormHttpConTextosExcesivos() {
        assertThatCode(() -> {
            mvc.perform(post("/productos/nuevo").with(csrf())
                    .param("sku", "S".repeat(41))
                    .param("name", "N".repeat(121))
                    .param("category", "Frutos secos")
                    .param("unit", "kg")
                    .param("minimumStock", "0")
                    .param("salePrice", "1000")
                    .param("description", "D".repeat(501)))
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrors("form", "sku"))
                .andExpect(model().attributeHasFieldErrors("form", "name"))
                .andExpect(model().attributeHasFieldErrors("form", "description"))
                .andExpect(content().string(containsString("class=\"notice danger\"")));
        }).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("El formulario de producto con valores negativos responde 200, no 500")
    void productFormHttpConValoresNegativos() throws Exception {
        mvc.perform(post("/productos/nuevo").with(csrf())
                .param("sku", "NEG-01")
                .param("name", "Producto negativo")
                .param("category", "Frutos secos")
                .param("unit", "kg")
                .param("minimumStock", "-10")
                .param("salePrice", "-100"))
            .andExpect(status().isOk())
            .andExpect(model().attributeHasFieldErrors("form", "minimumStock"))
            .andExpect(model().attributeHasFieldErrors("form", "salePrice"));
    }

    @Test
    @DisplayName("El formulario de entrada con valores inválidos responde 200 con errores de campo")
    void receiptFormHttpInvalido() {
        assertThatCode(() -> {
            mvc.perform(post("/entradas/nueva").with(csrf())
                    .param("productId", producto.id.toString())
                    .param("locationId", sala.id.toString())
                    .param("code", "C".repeat(61))
                    .param("quantity", "-1")
                    .param("unitCost", "-1")
                    .param("receivedOn", "")
                    .param("reason", "R".repeat(251)))
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrors("form", "code"))
                .andExpect(model().attributeHasFieldErrors("form", "quantity"))
                .andExpect(model().attributeHasFieldErrors("form", "unitCost"))
                .andExpect(model().attributeHasFieldErrors("form", "receivedOn"))
                .andExpect(model().attributeHasFieldErrors("form", "reason"))
                .andExpect(content().string(containsString("class=\"notice danger\"")));
        }).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Una venta con listas de líneas incompletas responde 422 con mensaje, no 500")
    void ventaConLineasIncompletas() throws Exception {
        mvc.perform(post("/ventas/nueva").with(csrf())
                .param("locationId", sala.id.toString())
                .param("productIds", producto.id.toString())
                .param("productIds", "9999")
                .param("quantities", "1")
                .param("payment", "EFECTIVO")
                .param("saleToken", "token-que-no-importa"))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(content().string(containsString("Completa todas las líneas de la venta.")))
            .andExpect(content().string(containsString("class=\"card error-card\"")));
    }

    @Test
    @DisplayName("Una venta con cantidad cero responde 422 con mensaje de negocio")
    void ventaConCantidadCero() throws Exception {
        MockHttpSession session = new MockHttpSession();
        mvc.perform(get("/ventas/nueva").session(session)).andExpect(status().isOk());
        String token = (String) session.getAttribute("saleToken");
        assertThat(token).isNotBlank();

        mvc.perform(post("/ventas/nueva").with(csrf()).session(session)
                .param("locationId", sala.id.toString())
                .param("productIds", producto.id.toString())
                .param("quantities", "0")
                .param("payment", "EFECTIVO")
                .param("saleToken", token))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(content().string(containsString("La cantidad debe ser mayor que cero.")));
    }

    @Test
    @DisplayName("Un ajuste de bodega con cantidad negativa responde 422, no 500")
    void ajusteConCantidadNegativa() throws Exception {
        mvc.perform(post("/bodega/ajustar").with(csrf())
                .param("lotId", lote.id.toString())
                .param("counted", "-1")
                .param("reason", "Prueba"))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(content().string(containsString("Cantidad fuera de rango.")));
    }
}

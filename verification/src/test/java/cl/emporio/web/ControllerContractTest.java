package cl.emporio.web;

import cl.emporio.model.Location;
import cl.emporio.model.Product;
import cl.emporio.model.Sale;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.test.context.support.WithMockUser;

import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Contrato HTTP de las rutas MVC principales: responden 200 con un usuario autenticado,
 * el HTML contiene los ids/clases reales de las plantillas y los errores de validación
 * vuelven con 200 (nunca con 500).
 */
@DisplayName("Contrato de las rutas MVC")
@WithMockUser(username = "operador", roles = "ADMIN")
class ControllerContractTest extends WebTestSupport {

    private Product producto;
    private Location sala;
    private Sale venta;

    @BeforeEach
    void prepararDatos() {
        producto = producto("ALM-01", "Almendras naturales", "kg", "2", "1001");
        sala = ubicacion("Sala principal");
        recibir(producto, sala, "LOTE-A", "10", clock.today().plusDays(30));
        venta = vender(sala, producto, "1");
    }

    @Test
    @DisplayName("El resumen responde con sus accesos rápidos y métricas")
    void resumen() throws Exception {
        mvc.perform(get("/"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("<h1>Inicio</h1>")))
            .andExpect(content().string(containsString("class=\"quick-actions\"")))
            .andExpect(content().string(containsString("Ventas de hoy")));
    }

    @Test
    @DisplayName("/productos muestra título, filtros y tabla con los datos del producto")
    void productos() throws Exception {
        mvc.perform(get("/productos"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("<h1>Productos</h1>")))
            .andExpect(content().string(containsString("class=\"filter-bar\"")))
            .andExpect(content().string(containsString("id=\"q\"")))
            .andExpect(content().string(containsString("<table")))
            .andExpect(content().string(containsString("ALM-01")))
            .andExpect(content().string(containsString("Almendras naturales")));
    }

    @Test
    @DisplayName("/ventas muestra el listado y el enlace para registrar una venta")
    void ventas() throws Exception {
        mvc.perform(get("/ventas"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("<h1>Ventas</h1>")))
            .andExpect(content().string(containsString("href=\"/ventas/nueva\"")))
            .andExpect(content().string(containsString("#" + venta.id)))
            .andExpect(content().string(containsString("Registrada")));
    }

    @Test
    @DisplayName("/movimientos muestra la tabla y el filtro por tipo")
    void movimientos() throws Exception {
        mvc.perform(get("/movimientos"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("<h1>Movimientos</h1>")))
            .andExpect(content().string(containsString("id=\"kind\"")))
            .andExpect(content().string(containsString("LOTE-A")))
            .andExpect(content().string(containsString("VENTA")));
    }

    @Test
    @DisplayName("/bodega muestra el filtro por ubicación y los lotes con existencias")
    void bodega() throws Exception {
        mvc.perform(get("/bodega"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("<h1>Bodega</h1>")))
            .andExpect(content().string(containsString("id=\"locationId\"")))
            .andExpect(content().string(containsString("LOTE-A")))
            .andExpect(content().string(containsString("Sala principal")));
    }

    @Test
    @DisplayName("/alertas muestra las dos secciones de reposición y vencimientos")
    void alertas() throws Exception {
        mvc.perform(get("/alertas"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("<h1>Alertas</h1>")))
            .andExpect(content().string(containsString("Productos por reponer")))
            .andExpect(content().string(containsString("Vencimientos y lotes vencidos")));
    }

    @Test
    @DisplayName("/productos/{id} muestra el detalle y la tabla de lotes")
    void detalleDeProducto() throws Exception {
        mvc.perform(get("/productos/" + producto.id))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Almendras naturales")))
            .andExpect(content().string(containsString("Lotes y ubicaciones")))
            .andExpect(content().string(containsString("LOTE-A")));
    }

    @Test
    @DisplayName("/ventas/{id} muestra el detalle y el total registrado")
    void detalleDeVenta() throws Exception {
        mvc.perform(get("/ventas/" + venta.id))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Venta #" + venta.id)))
            .andExpect(content().string(containsString("Total registrado")))
            .andExpect(content().string(containsString("LOTE-A")));
    }

    @Test
    @DisplayName("Los formularios de alta responden 200 con los ids reales de las plantillas")
    void formulariosDeAlta() throws Exception {
        mvc.perform(get("/productos/nuevo"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("<h1>Nuevo producto</h1>")))
            .andExpect(content().string(containsString("id=\"sku\"")))
            .andExpect(content().string(containsString("id=\"salePrice\"")))
            .andExpect(content().string(containsString("class=\"card form-card\"")));

        mvc.perform(get("/ventas/nueva"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("id=\"sale-form\"")))
            .andExpect(content().string(containsString("id=\"locationId\"")))
            .andExpect(content().string(containsString("id=\"payment\"")))
            .andExpect(content().string(containsString("name=\"saleToken\"")));

        mvc.perform(get("/entradas/nueva"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("<h1>Registrar entrada</h1>")))
            .andExpect(content().string(containsString("id=\"receivedOn\"")))
            .andExpect(content().string(containsString("id=\"quality\"")));
    }

    @Test
    @DisplayName("Los catálogos reales se sirven en /ubicaciones, /proveedores y /usuarios")
    void catalogos() throws Exception {
        mvc.perform(get("/ubicaciones"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("<h1>Ubicaciones</h1>")))
            .andExpect(content().string(containsString("class=\"catalog-grid\"")))
            .andExpect(content().string(containsString("id=\"name\"")))
            .andExpect(content().string(containsString("Sala principal")));

        mvc.perform(get("/proveedores"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("<h1>Proveedores</h1>")));

        mvc.perform(get("/usuarios"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("<h1>Equipo</h1>")));
    }

    @Test
    @DisplayName("/catalogo no tiene controlador propio: devuelve 404 y la plantilla catalog.html vive en los catálogos reales")
    void rutaCatalogoInexistente() throws Exception {
        mvc.perform(get("/catalogo")).andExpect(status().isNotFound());

        for (String ruta : List.of("/ubicaciones", "/proveedores", "/usuarios")) {
            mvc.perform(get(ruta))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("class=\"catalog-grid\"")));
        }
    }

    @Test
    @DisplayName("Un producto inválido vuelve con 200, errores de campo y sin 500")
    void productoInvalidoMuestraErrores() throws Exception {
        mvc.perform(post("/productos/nuevo").with(csrf())
                .param("sku", "")
                .param("name", "")
                .param("category", "Frutos secos")
                .param("unit", "kg")
                .param("minimumStock", "-1")
                .param("salePrice", "-1"))
            .andExpect(status().isOk())
            .andExpect(model().attributeHasFieldErrors("form", "sku"))
            .andExpect(model().attributeHasFieldErrors("form", "name"))
            .andExpect(model().attributeHasFieldErrors("form", "minimumStock"))
            .andExpect(model().attributeHasFieldErrors("form", "salePrice"))
            .andExpect(content().string(containsString("class=\"notice danger\"")))
            .andExpect(content().string(containsString("role=\"alert\"")))
            .andExpect(content().string(containsString("El código solo admite letras")));
    }

    @Test
    @DisplayName("Una entrada inválida vuelve con 200 y errores de campo, sin 500")
    void entradaInvalidaMuestraErrores() throws Exception {
        mvc.perform(post("/entradas/nueva").with(csrf())
                .param("productId", "")
                .param("locationId", "")
                .param("code", "")
                .param("quantity", "")
                .param("unitCost", "")
                .param("receivedOn", "")
                .param("reason", ""))
            .andExpect(status().isOk())
            .andExpect(model().attributeHasFieldErrors("form", "productId"))
            .andExpect(model().attributeHasFieldErrors("form", "locationId"))
            .andExpect(model().attributeHasFieldErrors("form", "code"))
            .andExpect(model().attributeHasFieldErrors("form", "quantity"))
            .andExpect(model().attributeHasFieldErrors("form", "unitCost"))
            .andExpect(model().attributeHasFieldErrors("form", "receivedOn"))
            .andExpect(content().string(containsString("class=\"notice danger\"")));
    }
}

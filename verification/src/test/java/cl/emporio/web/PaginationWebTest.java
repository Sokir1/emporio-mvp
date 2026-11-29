package cl.emporio.web;

import cl.emporio.model.Location;
import cl.emporio.model.Lot;
import cl.emporio.model.Product;
import cl.emporio.model.Sale;
import cl.emporio.service.command.CancelSaleCommand;
import cl.emporio.service.command.QualityChangeCommand;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.test.context.support.WithMockUser;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Controles de paginación renderizados por Thymeleaf: enlaces anterior/siguiente,
 * indicador de página y conservación de los filtros activos.
 */
@DisplayName("Controles de paginación en las vistas")
@WithMockUser(username = "operador", roles = "ADMIN")
class PaginationWebTest extends WebTestSupport {

    @Test
    @DisplayName("Ventas: enlaces de página conservan búsqueda y estado; página fuera de rango cae al final")
    void ventasConservaFiltrosYPaginaFueraDeRango() throws Exception {
        Product producto = producto("PAG-VEN", "Nueces de prueba", "kg", "1", "1000");
        Location sala = ubicacion("Sala paginación");
        recibir(producto, sala, "LOTE-VEN", "10", clock.today().plusDays(30));
        Sale primera = vender(sala, producto, "1");
        vender(sala, producto, "1");
        vender(sala, producto, "1");

        mvc.perform(get("/ventas").param("page", "1").param("size", "1")
                .param("q", "pruebas").param("status", "REGISTRADA"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("class=\"pagination\"")))
            .andExpect(content().string(containsString("aria-label=\"Paginación de ventas\"")))
            .andExpect(content().string(containsString("Página 1 de 3")))
            .andExpect(content().string(containsString("rel=\"next\"")))
            .andExpect(content().string(containsString("page=2")))
            .andExpect(content().string(containsString("q=pruebas")))
            .andExpect(content().string(containsString("status=REGISTRADA")))
            .andExpect(content().string(containsString("aria-disabled=\"true\"")));

        mvc.perform(get("/ventas").param("page", "99").param("size", "1"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Página 3 de 3")))
            .andExpect(content().string(containsString("page=2")))
            .andExpect(content().string(not(containsString("rel=\"next\""))));

        inventory.cancelSale(new CancelSaleCommand(primera.id, "Prueba de anulación", "supervisor"));
        mvc.perform(get("/ventas").param("status", "ANULADA").param("size", "10"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Página 1 de 1")))
            .andExpect(content().string(containsString("#" + primera.id)));
    }

    @Test
    @DisplayName("Movimientos: el tipo activo viaja en los enlaces anterior y siguiente")
    void movimientosConservaTipo() throws Exception {
        Product producto = producto("PAG-MOV", "Almendras de prueba", "kg", "1", "1000");
        Location sala = ubicacion("Sala movimientos");
        recibir(producto, sala, "LOTE-MOV", "10", clock.today().plusDays(30));
        vender(sala, producto, "1");
        vender(sala, producto, "1");

        mvc.perform(get("/movimientos").param("page", "1").param("size", "1").param("kind", "VENTA"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("class=\"pagination\"")))
            .andExpect(content().string(containsString("Página 1 de 2")))
            .andExpect(content().string(containsString("rel=\"next\"")))
            .andExpect(content().string(containsString("page=2")))
            .andExpect(content().string(containsString("kind=VENTA")));

        mvc.perform(get("/movimientos").param("page", "2").param("size", "1").param("kind", "VENTA"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Página 2 de 2")))
            .andExpect(content().string(containsString("rel=\"prev\"")))
            .andExpect(content().string(containsString("page=1")))
            .andExpect(content().string(containsString("kind=VENTA")))
            .andExpect(content().string(not(containsString("rel=\"next\""))));
    }

    @Test
    @DisplayName("Bodega: filtros de calidad y vencimiento se conservan al paginar")
    void bodegaConservaCalidadYVencimiento() throws Exception {
        Product producto = producto("PAG-BOD", "Queso de prueba", "kg", "1", "1000");
        Location sala = ubicacion("Sala bodega");
        recibir(producto, sala, "LOTE-BOD-1", "2", clock.today().plusDays(5));
        recibir(producto, sala, "LOTE-BOD-2", "2", clock.today().plusDays(10));
        Lot retenido = recibir(producto, sala, "LOTE-BOD-3", "2", clock.today().plusDays(15));
        inventory.quality(new QualityChangeCommand(retenido.id, "RETENIDO", "Revisión de prueba", "supervisor"));

        mvc.perform(get("/bodega").param("page", "1").param("size", "1")
                .param("quality", "APTO").param("expiry", "POR_VENCER"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("id=\"quality\"")))
            .andExpect(content().string(containsString("id=\"expiry\"")))
            .andExpect(content().string(containsString("class=\"pagination\"")))
            .andExpect(content().string(containsString("Página 1 de 2")))
            .andExpect(content().string(containsString("quality=APTO")))
            .andExpect(content().string(containsString("expiry=POR_VENCER")));

        mvc.perform(get("/bodega").param("page", "1").param("size", "1").param("quality", "APTO"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Página 1 de 2")))
            .andExpect(content().string(containsString("quality=APTO")))
            .andExpect(content().string(containsString("LOTE-BOD-2")));
    }

    @Test
    @DisplayName("Historial de producto: filtros propios y controles de página")
    void historialDeProductoPaginaYFiltra() throws Exception {
        Product producto = producto("PAG-HIS", "Pasas de prueba", "kg", "1", "1000");
        Location sala = ubicacion("Sala historial");
        recibir(producto, sala, "LOTE-HIS", "10", clock.today().plusDays(30));
        vender(sala, producto, "1");
        vender(sala, producto, "1");

        mvc.perform(get("/productos/" + producto.id).param("page", "1").param("size", "1")
                .param("kind", "VENTA"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("id=\"history-q\"")))
            .andExpect(content().string(containsString("id=\"history-kind\"")))
            .andExpect(content().string(containsString("aria-label=\"Paginación del historial del producto\"")))
            .andExpect(content().string(containsString("Página 1 de 2")))
            .andExpect(content().string(containsString("rel=\"next\"")))
            .andExpect(content().string(containsString("page=2")))
            .andExpect(content().string(containsString("kind=VENTA")));

        mvc.perform(get("/productos/" + producto.id).param("kind", "ENTRADA").param("size", "10"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Página 1 de 1")))
            .andExpect(content().string(containsString("ENTRADA")))
            .andExpect(content().string(containsString("LOTE-HIS")));
    }
}

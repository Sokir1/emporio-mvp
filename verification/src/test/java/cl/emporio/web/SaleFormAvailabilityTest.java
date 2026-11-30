package cl.emporio.web;

import cl.emporio.model.Location;
import cl.emporio.model.Lot;
import cl.emporio.model.Product;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.test.context.support.WithMockUser;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Selector de producto con disponibilidad por ubicación (feature F1 de la auditoría).
 *
 * <p>Antes el formulario sumaba el disponible de todas las ubicaciones y la venta
 * descontaba solo la elegida: un producto que existía únicamente en "Resguardo" se veía
 * disponible al vender desde "Sala" y terminaba en 422. Estas pruebas fijan el contrato
 * nuevo: con {@code locationId} el formulario solo ofrece lo vendible en ese lugar, el
 * total mostrado es el de esa ubicación y la venta ofrecida se registra sin error de
 * stock. Sin JavaScript, el mismo formulario sigue funcionando con el botón GET.</p>
 */
@DisplayName("Formulario de venta filtrado por ubicación")
@WithMockUser(username = "vendedor", roles = "VENTAS")
class SaleFormAvailabilityTest extends WebTestSupport {

    private Location sala;
    private Location resguardo;
    private Product soloSala;
    private Product soloResguardo;
    private Product enAmbas;

    @BeforeEach
    void prepararCatalogo() {
        sala = ubicacion("Sala A");
        resguardo = ubicacion("Resguardo B");
        soloSala = producto("SOLO-A", "Almendra solo en A", "kg", "1", "1000");
        soloResguardo = producto("SOLO-B", "Nuez solo en B", "kg", "1", "2000");
        enAmbas = producto("AMBAS", "Ciruela en ambas", "kg", "1", "3000");
        recibir(soloSala, sala, "LOTE-A", "5", clock.today().plusDays(20));
        recibir(soloResguardo, resguardo, "LOTE-B", "7", clock.today().plusDays(20));
        recibir(enAmbas, sala, "LOTE-AB-A", "2", clock.today().plusDays(20));
        recibir(enAmbas, resguardo, "LOTE-AB-B", "3", clock.today().plusDays(20));
    }

    @Test
    @DisplayName("GET /ventas/nueva?locationId=B no ofrece lo que solo existe en A y muestra el disponible de B")
    void formularioFiltraPorUbicacion() throws Exception {
        mvc.perform(get("/ventas/nueva").param("locationId", resguardo.id.toString()))
            .andExpect(status().isOk())
            .andExpect(model().attribute("locationId", resguardo.id))
            .andExpect(model().attribute("locationName", "Resguardo B"))
            .andExpect(content().string(containsString("Nuez solo en B")))
            .andExpect(content().string(containsString("Ciruela en ambas")))
            .andExpect(content().string(containsString("Disponible en Resguardo B: 7 kg")))
            // La ciruela existe en A y B: solo se ofrece el stock de B, no la suma (5).
            .andExpect(content().string(containsString("Disponible en Resguardo B: 3 kg")))
            .andExpect(content().string(not(containsString("Almendra solo en A"))))
            // Sin JavaScript el formulario conserva un botón GET para refrescar la lista.
            .andExpect(content().string(containsString("id=\"check-availability\"")))
            .andExpect(content().string(containsString("formmethod=\"get\"")))
            .andExpect(content().string(containsString("formnovalidate")))
            .andExpect(content().string(containsString("class=\"sale-product-filter\"")));
    }

    @Test
    @DisplayName("Sin locationId se mantiene el listado histórico con los totales de todas las ubicaciones")
    void sinUbicacionConservaElContratoAnterior() throws Exception {
        mvc.perform(get("/ventas/nueva"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Almendra solo en A")))
            .andExpect(content().string(containsString("Nuez solo en B")))
            .andExpect(content().string(not(containsString("Solo se ofrecen productos con stock disponible en"))))
            .andExpect(content().string(not(containsString("Disponible en Resguardo B:"))));
    }

    @Test
    @DisplayName("Una venta desde B de un producto que sí está en B se registra y descuenta solo ese lote")
    void ventaDesdeBNoFallaPorStock() throws Exception {
        MockHttpSession session = new MockHttpSession();
        mvc.perform(get("/ventas/nueva").param("locationId", resguardo.id.toString()).session(session))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Nuez solo en B")))
            .andExpect(content().string(not(containsString("Almendra solo en A"))));

        String token = (String) session.getAttribute("saleToken");
        assertThat(token).isNotBlank();

        mvc.perform(post("/ventas/nueva").with(csrf()).session(session)
                .param("locationId", resguardo.id.toString())
                .param("productIds", soloResguardo.id.toString())
                .param("quantities", "2")
                .param("payment", "EFECTIVO")
                .param("saleToken", token))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrlPattern("/ventas/*"));

        assertThat(sales.count()).isEqualTo(1);
        assertThat(cantidadDeLotes(soloResguardo)).isEqualByComparingTo("5");
        assertThat(cantidadDeLotes(soloSala)).isEqualByComparingTo("5");
        assertThat(cantidadDeLotes(enAmbas)).isEqualByComparingTo("5");
    }

    @Test
    @DisplayName("Una ubicación inexistente en el parámetro responde 404, no un formulario sin filtrar")
    void ubicacionInexistenteResponde404() throws Exception {
        mvc.perform(get("/ventas/nueva").param("locationId", "999999"))
            .andExpect(status().isNotFound());
    }

    private BigDecimal cantidadDeLotes(Product producto) {
        List<Lot> lotes = lots.findByProductIdOrderByIdAsc(producto.id);
        return lotes.stream().map(lote -> lote.quantity).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}

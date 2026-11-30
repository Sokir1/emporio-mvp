package cl.emporio.web;

import cl.emporio.controller.WebAdvice;
import cl.emporio.model.Location;
import cl.emporio.model.Lot;
import cl.emporio.model.Product;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Etiqueta imprimible por lote (feature F2 de la auditoría ola 0).
 *
 * <p>Comprueba el contrato HTML de {@code GET /bodega/lotes/{id}/etiqueta} con el rol
 * elegido: la ruta es AUTENTICADA (ADMIN y VENTAS), porque solo repite datos que ambos
 * roles ya ven en {@code /bodega} y en el detalle del producto. También cubre el 404 de
 * un lote inexistente, que pasa por {@code WebAdvice} y conserva el estado HTTP.</p>
 */
@DisplayName("Etiqueta imprimible por lote")
class EtiquetaLoteTest extends WebTestSupport {

    private final WebAdvice.DisplayFormat formato = new WebAdvice.DisplayFormat();

    @Test
    @DisplayName("ADMIN ve producto, código, ubicación, recepción, vencimiento y cantidad")
    void etiquetaMuestraLosDatosDelLote() throws Exception {
        Product producto = producto("ETQ-001", "Almendra de etiqueta", "kg", "1", "1200");
        Location ubicacion = ubicacion("Cámara de etiquetas");
        Lot lote = recibir(producto, ubicacion, "LOTE-ETQ-001", "12.5", clock.today().plusDays(45));

        mvc.perform(get("/bodega/lotes/" + lote.id + "/etiqueta")
                .with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
            .andExpect(content().string(containsString(producto.name)))
            .andExpect(content().string(containsString(lote.code)))
            .andExpect(content().string(containsString(ubicacion.name)))
            .andExpect(content().string(containsString(formato.date(lote.receivedOn))))
            .andExpect(content().string(containsString(formato.date(lote.expiresOn))))
            .andExpect(content().string(containsString("12,5 kg")));
    }

    @Test
    @DisplayName("VENTAS también abre la etiqueta: es una vista de solo lectura")
    void ventasPuedeAbrirLaEtiqueta() throws Exception {
        Product producto = producto("ETQ-002", "Nuez de etiqueta", "kg", "1", "1500");
        Location ubicacion = ubicacion("Sala de etiquetas");
        Lot lote = recibir(producto, ubicacion, "LOTE-ETQ-002", "3", clock.today().plusDays(10));

        mvc.perform(get("/bodega/lotes/" + lote.id + "/etiqueta")
                .with(user("vendedor").roles("VENTAS")))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
            .andExpect(content().string(containsString(producto.name)))
            .andExpect(content().string(containsString(lote.code)));
    }

    @Test
    @DisplayName("Un lote inexistente responde 404, no una página amable con 200")
    void loteInexistenteResponde404() throws Exception {
        mvc.perform(get("/bodega/lotes/999999/etiqueta")
                .with(user("admin").roles("ADMIN")))
            .andExpect(status().isNotFound());
    }
}

package cl.emporio.web;

import cl.emporio.model.Location;
import cl.emporio.model.Lot;
import cl.emporio.model.Movement;
import cl.emporio.model.Product;
import cl.emporio.service.ReportesService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Reporte ejecutivo: autorización, exportación CSV a prueba de fórmulas y
 * conciliación entre la cantidad de cada lote y la suma de sus movimientos.
 *
 * <p>La pantalla y el CSV viven bajo {@code /reportes/**}, que {@code SecurityConfig}
 * reserva a ADMIN; estas pruebas lo comprueban de punta a punta con MockMvc.</p>
 */
@DisplayName("Reporte ejecutivo y exportación CSV")
class ReportesEjecutivoTest extends WebTestSupport {

    @Autowired private ReportesService reportes;

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    @DisplayName("ADMIN obtiene 200 en la pantalla y en el CSV")
    void adminObtieneLaPantallaYElCsv() throws Exception {
        Product producto = producto("REP-01", "Almendra del reporte", "kg", "1", "1000");
        Location bodega = ubicacion("Bodega del reporte");
        recibir(producto, bodega, "LOTE-REP-01", "10", clock.today().plusDays(10));
        vender(bodega, producto, "2");

        mvc.perform(get("/reportes/ejecutivo"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("<h1>Reporte ejecutivo</h1>")))
            .andExpect(content().string(containsString("Productos más vendidos")))
            .andExpect(content().string(containsString("Valorización por ubicación")))
            .andExpect(content().string(containsString("Conciliación lote vs movimientos")))
            .andExpect(content().string(containsString("Almendra del reporte")));

        mvc.perform(get("/reportes/ejecutivo/csv"))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, containsString("attachment")))
            .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION,
                containsString("reporte-ejecutivo-" + clock.today())))
            .andExpect(content().contentTypeCompatibleWith(new MediaType("text", "csv")))
            .andExpect(content().string(containsString("Resumen de ventas")))
            .andExpect(content().string(containsString("Valorización de inventario")))
            .andExpect(content().string(containsString("Conciliación lote vs movimientos")));
    }

    @Test
    @WithMockUser(username = "vendedor", roles = "VENTAS")
    @DisplayName("VENTAS recibe 403 en la pantalla y en el CSV")
    void ventasRecibe403() throws Exception {
        mvc.perform(get("/reportes/ejecutivo"))
            .andExpect(status().isForbidden());
        mvc.perform(get("/reportes/ejecutivo/csv"))
            .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    @DisplayName("El CSV neutraliza fórmulas y el helper cubre todos los prefijos peligrosos")
    void csvNeutralizaLaInyeccionDeFormulas() throws Exception {
        Product producto = producto("REP-INY", "=SUM(A1:A9)", "kg", "0", "1200");
        Location bodega = ubicacion("+CMD|' /C calc'!A0");
        recibir(producto, bodega, "-2+3", "5", clock.today().plusDays(10));
        recibir(producto, bodega, "@LOTE", "2", clock.today().plusDays(20));
        vender(bodega, producto, "1");

        MvcResult resultado = mvc.perform(get("/reportes/ejecutivo/csv"))
            .andExpect(status().isOk())
            .andReturn();
        String csv = resultado.getResponse().getContentAsString(StandardCharsets.UTF_8);

        assertThat(csv)
            .as("Las celdas con =, +, - y @ deben salir con apóstrofo delante")
            .contains("\"'=SUM(A1:A9)\"")
            .contains("\"'+CMD|' /C calc'!A0\"")
            .contains("\"'-2+3\"")
            .contains("\"'@LOTE\"")
            .doesNotContain("\"=SUM(A1:A9)\"")
            .doesNotContain("\"+CMD|' /C calc'!A0\"");

        assertThat(ReportesService.csv("=SUM(A1:A9)")).isEqualTo("\"'=SUM(A1:A9)\"");
        assertThat(ReportesService.csv("+1")).isEqualTo("\"'+1\"");
        assertThat(ReportesService.csv("-1")).isEqualTo("\"'-1\"");
        assertThat(ReportesService.csv("@1")).isEqualTo("\"'@1\"");
        assertThat(ReportesService.csv("\t=1")).isEqualTo("\"'\t=1\"");
        assertThat(ReportesService.csv("\r=1")).isEqualTo("\"'\r=1\"");
        assertThat(ReportesService.csv(" =SUM(A1:A9)")).isEqualTo("\"' =SUM(A1:A9)\"");
        assertThat(ReportesService.csv("Almendra")).isEqualTo("\"Almendra\"");
        assertThat(ReportesService.csv("=dice \"hola\"")).isEqualTo("\"'=dice \"\"hola\"\"\"");
        assertThat(ReportesService.csv(null)).isEqualTo("\"\"");
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    @DisplayName("La conciliación acepta lotes consistentes y detecta un descuadre sintético")
    void conciliacionDetectaDescuadres() {
        Product producto = producto("REP-CONC", "Nuez de conciliación", "kg", "0", "1500");
        Location bodega = ubicacion("Bodega de conciliación");
        Lot consistente = recibir(producto, bodega, "LOTE-CONSISTENTE", "10", clock.today().plusDays(30));
        // La venta deja el lote en 7 y sus movimientos en +10 -3 = 7: sigue consistente.
        vender(bodega, producto, "3");

        Lot descuadrado = new Lot();
        descuadrado.product = producto;
        descuadrado.location = bodega;
        descuadrado.code = "LOTE-DESCUADRADO";
        descuadrado.quantity = new BigDecimal("5.000");
        descuadrado.unitCost = new BigDecimal("1500");
        descuadrado.receivedOn = clock.today();
        descuadrado.quality = "APTO";
        descuadrado = lots.save(descuadrado);

        Movement movimientoSintetico = new Movement();
        movimientoSintetico.lot = descuadrado;
        movimientoSintetico.createdAt = clock.now();
        movimientoSintetico.kind = "ENTRADA";
        movimientoSintetico.quantity = new BigDecimal("2.000");
        movimientoSintetico.actor = "prueba-de-conciliacion";
        movimientoSintetico.reason = "Movimiento sintético para probar la invariante";
        movements.save(movimientoSintetico);

        ReportesService.Conciliacion conciliacion = reportes.conciliar();

        assertThat(conciliacion.lotesRevisados()).isEqualTo(2);
        assertThat(conciliacion.movimientosRevisados()).isEqualTo(3);
        assertThat(conciliacion.lotesConsistentes()).isEqualTo(1);
        assertThat(conciliacion.consistente()).isFalse();
        assertThat(conciliacion.cantidadDiscrepancias()).isEqualTo(1);
        assertThat(conciliacion.discrepancias())
            .extracting(ReportesService.DiscrepanciaLote::loteId)
            .doesNotContain(consistente.id)
            .containsExactly(descuadrado.id);

        ReportesService.DiscrepanciaLote discrepancia = conciliacion.discrepancias().get(0);
        assertThat(discrepancia.codigo()).isEqualTo("LOTE-DESCUADRADO");
        assertThat(discrepancia.producto()).isEqualTo("Nuez de conciliación");
        assertThat(discrepancia.ubicacion()).isEqualTo("Bodega de conciliación");
        assertThat(discrepancia.cantidadLote()).isEqualByComparingTo("5.000");
        assertThat(discrepancia.sumaMovimientos()).isEqualByComparingTo("2.000");
        assertThat(discrepancia.diferencia()).isEqualByComparingTo("3.000");
        assertThat(discrepancia.movimientos()).isEqualTo(1);
        assertThat(conciliacion.diferenciaTotalAbsoluta()).isEqualByComparingTo("3.000");
    }
}

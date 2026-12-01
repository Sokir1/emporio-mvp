package cl.emporio.web;

import cl.emporio.model.Location;
import cl.emporio.model.Lot;
import cl.emporio.model.Product;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Contrato de la API REST versionada ({@code /api/v1}) y de su documentación OpenAPI.
 *
 * <p>Cubre forma de las respuestas, errores RFC 7807, autorización, CSRF por cabecera y la
 * auditoría de conciliación. Los datos se crean con los servicios reales de inventario para
 * que la prueba valide el comportamiento de punta a punta y no una respuesta simulada.</p>
 */
@DisplayName("Contrato de la API REST /api/v1")
class ApiV1ContractTest extends WebTestSupport {

    private static final MediaType PROBLEM_JSON = MediaType.valueOf("application/problem+json");

    @Test
    @DisplayName("Sin sesión la API responde JSON 401 y nunca redirige al login")
    void sinSesionRespondeJson401() throws Exception {
        for (String ruta : List.of("/api/v1/products", "/api/v1/products/1", "/api/v1/alerts",
                "/api/v1/sales", "/api/v1/movements", "/api/v1/reconciliation", "/api/v1/csrf")) {
            mvc.perform(get(ruta))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.error").value("no_autenticado"));
        }
    }

    @Test
    @DisplayName("GET /products devuelve la página con stock disponible y estado")
    void productosConDisponibilidad() throws Exception {
        Product producto = producto("API-001", "Almendra API", "kg", "10", "1200");
        Location bodega = ubicacion("Bodega API");
        recibir(producto, bodega, "LOTE-API-1", "5", clock.today().plusDays(3));

        mvc.perform(get("/api/v1/products").with(user("vendedor").roles("VENTAS")))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.page").value(1))
            .andExpect(jsonPath("$.total").value(1))
            .andExpect(jsonPath("$.items", hasSize(1)))
            .andExpect(jsonPath("$.items[0].sku").value("API-001"))
            .andExpect(jsonPath("$.items[0].availableStock").value(5.0))
            .andExpect(jsonPath("$.items[0].physicalStock").value(5.0))
            .andExpect(jsonPath("$.items[0].status").value("BAJO"));
    }

    @Test
    @DisplayName("GET /products/{id} incluye los lotes; un id inexistente devuelve ProblemDetail 404")
    void detalleDeProductoYNoEncontrado() throws Exception {
        Product producto = producto("API-002", "Nuez API", "kg", "1", "1500");
        Location bodega = ubicacion("Bodega detalle");
        recibir(producto, bodega, "LOTE-API-2", "2", clock.today().plusDays(20));

        mvc.perform(get("/api/v1/products/" + producto.id).with(user("vendedor").roles("VENTAS")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.product.sku").value("API-002"))
            .andExpect(jsonPath("$.product.availableStock").value(2.0))
            .andExpect(jsonPath("$.lots", hasSize(1)))
            .andExpect(jsonPath("$.lots[0].code").value("LOTE-API-2"))
            .andExpect(jsonPath("$.lots[0].available").value(true));

        mvc.perform(get("/api/v1/products/999999").with(user("vendedor").roles("VENTAS")))
            .andExpect(status().isNotFound())
            .andExpect(content().contentTypeCompatibleWith(PROBLEM_JSON))
            .andExpect(jsonPath("$.status").value(404))
            .andExpect(jsonPath("$.error").value("recurso_no_encontrado"))
            .andExpect(jsonPath("$.title").value("Recurso no encontrado"))
            .andExpect(jsonPath("$.detail").value("Producto no encontrado."))
            .andExpect(jsonPath("$.instance").value("/api/v1/products/999999"));
    }

    @Test
    @DisplayName("GET /products/{id}: el costo unitario se oculta a VENTAS y se mantiene para ADMIN")
    void detalleNoExponeCostoAVentas() throws Exception {
        Product producto = producto("API-004", "Café API", "kg", "1", "1500");
        Location bodega = ubicacion("Bodega costo");
        recibir(producto, bodega, "LOTE-API-4", "2", clock.today().plusDays(20));

        mvc.perform(get("/api/v1/products/" + producto.id).with(user("vendedor").roles("VENTAS")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lots", hasSize(1)))
            .andExpect(jsonPath("$.lots[0].code").value("LOTE-API-4"))
            .andExpect(jsonPath("$.lots[0].unitCost").doesNotExist());

        MvcResult respuestaAdmin = mvc.perform(
                get("/api/v1/products/" + producto.id).with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lots[0].unitCost").exists())
            .andReturn();
        Number costo = JsonPath.read(respuestaAdmin.getResponse().getContentAsString(),
            "$.lots[0].unitCost");
        assertThat(new BigDecimal(costo.toString())).isEqualByComparingTo("500");
    }

    @Test
    @DisplayName("GET /alerts separa stock bajo y vencimientos próximos")
    void alertasDeStockYVencimiento() throws Exception {
        Product producto = producto("API-003", "Queso API", "kg", "10", "5000");
        Location bodega = ubicacion("Bodega alertas");
        recibir(producto, bodega, "LOTE-API-3", "5", clock.today().plusDays(3));

        mvc.perform(get("/api/v1/alerts").with(user("vendedor").roles("VENTAS")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.today").value(clock.today().toString()))
            .andExpect(jsonPath("$.lowStock", hasSize(1)))
            .andExpect(jsonPath("$.lowStock[0].sku").value("API-003"))
            .andExpect(jsonPath("$.lowStock[0].status").value("BAJO"))
            .andExpect(jsonPath("$.expiringSoon", hasSize(1)))
            .andExpect(jsonPath("$.expiringSoon[0].code").value("LOTE-API-3"))
            .andExpect(jsonPath("$.expiringSoon[0].daysUntilExpiry").value(3))
            .andExpect(jsonPath("$.expiringSoon[0].expired").value(false));
    }

    @Test
    @DisplayName("POST /sales crea la venta, descuenta stock y aparece en /sales y /movements")
    void crearVentaYConsultarHistorial() throws Exception {
        Product producto = producto("API-004", "Ciruela API", "kg", "0", "1200");
        Location bodega = ubicacion("Bodega ventas");
        recibir(producto, bodega, "LOTE-API-4", "10", clock.today().plusDays(30));

        mvc.perform(post("/api/v1/sales")
                .with(user("vendedor").roles("VENTAS"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(ventaJson(bodega, producto, "2", "EFECTIVO")))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.id").isNumber())
            .andExpect(jsonPath("$.paymentMethod").value("EFECTIVO"))
            .andExpect(jsonPath("$.actor").value("vendedor"))
            .andExpect(jsonPath("$.total").value(2400))
            .andExpect(jsonPath("$.cancelled").value(false));

        mvc.perform(get("/api/v1/sales").with(user("vendedor").roles("VENTAS")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(1))
            .andExpect(jsonPath("$.items[0].total").value(2400));

        mvc.perform(get("/api/v1/movements").with(user("vendedor").roles("VENTAS")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items", hasSize(2)))
            .andExpect(jsonPath("$.items[0].kind").value("VENTA"))
            .andExpect(jsonPath("$.items[0].productName").value("Ciruela API"))
            .andExpect(jsonPath("$.items[0].quantity").value(-2.0));

        BigDecimal existencia = lots.findByProductIdOrderByIdAsc(producto.id).get(0).quantity;
        assertThat(existencia).isEqualByComparingTo("8");
    }

    @Test
    @DisplayName("La venta valida el cuerpo (400), las reglas de negocio (422) y el CSRF (403)")
    void erroresDeLaVenta() throws Exception {
        Product producto = producto("API-005", "Pasas API", "kg", "0", "900");
        Location bodega = ubicacion("Bodega errores");

        mvc.perform(post("/api/v1/sales")
                .with(user("vendedor").roles("VENTAS"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"locationId": %d, "paymentMethod": "EFECTIVO", "items": []}
                    """.formatted(bodega.id)))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentTypeCompatibleWith(PROBLEM_JSON))
            .andExpect(jsonPath("$.status").value(400))
            .andExpect(jsonPath("$.error").value("datos_invalidos"))
            .andExpect(jsonPath("$.errors", not(empty())));

        mvc.perform(post("/api/v1/sales")
                .with(user("vendedor").roles("VENTAS"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(ventaJson(bodega, producto, "1", "EFECTIVO")))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(content().contentTypeCompatibleWith(PROBLEM_JSON))
            .andExpect(jsonPath("$.status").value(422))
            .andExpect(jsonPath("$.error").value("regla_negocio"))
            .andExpect(jsonPath("$.detail", containsString("Stock insuficiente")));

        mvc.perform(post("/api/v1/sales")
                .with(user("vendedor").roles("VENTAS"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(ventaJson(bodega, producto, "1", "EFECTIVO")))
            .andExpect(status().isForbidden())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.error").value("no_autorizado"));

        assertThat(sales.count()).isZero();
    }

    @Test
    @DisplayName("Un formato de cuerpo no soportado devuelve 415 y un Accept imposible 406, en ProblemDetail")
    void tipoDeContenidoNoSoportadoDevuelve415() throws Exception {
        Product producto = producto("API-415", "Almendra 415", "kg", "0", "1200");
        Location bodega = ubicacion("Bodega 415");
        // Con stock la venta llega a responder 201; ahí es donde el Accept imposible
        // obliga a Spring a negociar y produce el 406 que el advice convierte en ProblemDetail.
        recibir(producto, bodega, "LOTE-415", "2", clock.today().plusDays(10));

        mvc.perform(post("/api/v1/sales")
                .with(user("vendedor").roles("VENTAS"))
                .with(csrf())
                .contentType(MediaType.TEXT_PLAIN)
                .content("cantidad=1"))
            .andExpect(status().isUnsupportedMediaType())
            .andExpect(content().contentTypeCompatibleWith(PROBLEM_JSON))
            .andExpect(jsonPath("$.status").value(415))
            .andExpect(jsonPath("$.error").value("tipo_no_soportado"))
            .andExpect(jsonPath("$.instance").value("/api/v1/sales"));

        mvc.perform(post("/api/v1/sales")
                .with(user("vendedor").roles("VENTAS"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_XML)
                .content(ventaJson(bodega, producto, "1", "EFECTIVO")))
            .andExpect(status().isNotAcceptable())
            .andExpect(content().contentTypeCompatibleWith(PROBLEM_JSON))
            .andExpect(jsonPath("$.status").value(406))
            .andExpect(jsonPath("$.error").value("tipo_no_aceptable"))
            .andExpect(jsonPath("$.instance").value("/api/v1/sales"));
    }

    @Test
    @DisplayName("El token CSRF de GET /csrf permite escribir reenviándolo en X-XSRF-TOKEN")
    void csrfPorCabecera() throws Exception {
        Product producto = producto("API-006", "Almendra CSRF", "kg", "0", "1000");
        Location bodega = ubicacion("Bodega CSRF");
        recibir(producto, bodega, "LOTE-API-6", "4", clock.today().plusDays(30));

        MvcResult resultado = mvc.perform(get("/api/v1/csrf").with(user("vendedor").roles("VENTAS")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.headerName").isNotEmpty())
            .andExpect(jsonPath("$.token").isNotEmpty())
            .andReturn();

        String cuerpo = resultado.getResponse().getContentAsString();
        String cabecera = JsonPath.read(cuerpo, "$.headerName");
        String token = JsonPath.read(cuerpo, "$.token");
        MockHttpSession sesion = (MockHttpSession) resultado.getRequest().getSession(false);
        Cookie cookie = resultado.getResponse().getCookie("XSRF-TOKEN");
        assertThat(cookie != null || sesion != null)
            .as("El token debe quedar en la cookie XSRF-TOKEN o en la sesión")
            .isTrue();

        MockHttpServletRequestBuilder peticion = post("/api/v1/sales")
            .with(user("vendedor").roles("VENTAS"))
            .header(cabecera, token)
            .contentType(MediaType.APPLICATION_JSON)
            .content(ventaJson(bodega, producto, "1", "TARJETA"));
        if (sesion != null) peticion.session(sesion);
        if (cookie != null) peticion.cookie(cookie);

        mvc.perform(peticion)
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.paymentMethod").value("TARJETA"));
    }

    @Test
    @DisplayName("Repetir POST /sales con la misma Idempotency-Key devuelve la misma respuesta y no duplica la venta")
    void reintentoConMismaClaveNoDuplicaVenta() throws Exception {
        Product producto = producto("API-IDEM-1", "Almendra idempotente", "kg", "0", "1200");
        Location bodega = ubicacion("Bodega idempotencia");
        recibir(producto, bodega, "LOTE-IDEM-1", "10", clock.today().plusDays(30));
        String clave = UUID.randomUUID().toString();

        MvcResult primera = mvc.perform(ventaApi(bodega, producto, "2", "EFECTIVO", clave))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.total").value(2400))
            .andReturn();

        MvcResult reintento = mvc.perform(ventaApi(bodega, producto, "2", "EFECTIVO", clave))
            .andExpect(status().isCreated())
            .andReturn();

        assertThat(reintento.getResponse().getContentAsString())
            .as("El reintento devuelve el cuerpo guardado de la primera venta")
            .isEqualTo(primera.getResponse().getContentAsString());
        assertThat(sales.count()).isEqualTo(1);
        assertThat(lots.findByProductIdOrderByIdAsc(producto.id).get(0).quantity)
            .isEqualByComparingTo("8");
        assertThat(movements.count()).isEqualTo(2);
    }

    @Test
    @DisplayName("Idempotency-Key distintas registran dos ventas normales")
    void clavesDistintasCreanVentasDistintas() throws Exception {
        Product producto = producto("API-IDEM-2", "Nuez idempotente", "kg", "0", "1000");
        Location bodega = ubicacion("Bodega claves distintas");
        recibir(producto, bodega, "LOTE-IDEM-2", "10", clock.today().plusDays(30));

        MvcResult primera = mvc.perform(ventaApi(bodega, producto, "1", "EFECTIVO",
                UUID.randomUUID().toString()))
            .andExpect(status().isCreated())
            .andReturn();
        MvcResult segunda = mvc.perform(ventaApi(bodega, producto, "1", "TARJETA",
                UUID.randomUUID().toString()))
            .andExpect(status().isCreated())
            .andReturn();

        Number primerId = JsonPath.read(primera.getResponse().getContentAsString(), "$.id");
        Number segundoId = JsonPath.read(segunda.getResponse().getContentAsString(), "$.id");
        assertThat(segundoId.longValue()).isNotEqualTo(primerId.longValue());
        assertThat(sales.count()).isEqualTo(2);
        assertThat(lots.findByProductIdOrderByIdAsc(producto.id).get(0).quantity)
            .isEqualByComparingTo("8");
    }

    @Test
    @DisplayName("Sin Idempotency-Key cada POST crea una venta nueva (contrato actual)")
    void sinClaveMantieneElComportamientoActual() throws Exception {
        Product producto = producto("API-IDEM-3", "Pasas sin clave", "kg", "0", "900");
        Location bodega = ubicacion("Bodega sin clave");
        recibir(producto, bodega, "LOTE-IDEM-3", "10", clock.today().plusDays(30));

        MvcResult primera = mvc.perform(ventaApi(bodega, producto, "1", "EFECTIVO", null))
            .andExpect(status().isCreated())
            .andReturn();
        MvcResult segunda = mvc.perform(ventaApi(bodega, producto, "1", "EFECTIVO", null))
            .andExpect(status().isCreated())
            .andReturn();

        Number primerId = JsonPath.read(primera.getResponse().getContentAsString(), "$.id");
        Number segundoId = JsonPath.read(segunda.getResponse().getContentAsString(), "$.id");
        assertThat(segundoId.longValue()).isNotEqualTo(primerId.longValue());
        assertThat(sales.count()).isEqualTo(2);
        assertThat(lots.findByProductIdOrderByIdAsc(producto.id).get(0).quantity)
            .isEqualByComparingTo("8");
    }

    @Test
    @DisplayName("Una venta fallida con Idempotency-Key no se cachea y el reintento puede completarse")
    void unaVentaFallidaNoQuedaCacheadaBajoLaClave() throws Exception {
        Product producto = producto("API-IDEM-4", "Almendra reintento", "kg", "0", "1000");
        Location bodega = ubicacion("Bodega reintento");
        recibir(producto, bodega, "LOTE-IDEM-4", "1", clock.today().plusDays(30));
        String clave = UUID.randomUUID().toString();

        mvc.perform(ventaApi(bodega, producto, "2", "EFECTIVO", clave))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.error").value("regla_negocio"));

        // El reintento con la misma clave vuelve a ejecutar la venta, ahora con stock.
        recibir(producto, bodega, "LOTE-IDEM-5", "5", clock.today().plusDays(40));
        mvc.perform(ventaApi(bodega, producto, "2", "EFECTIVO", clave))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.total").value(2000));

        assertThat(sales.count()).isEqualTo(1);
        // Dos entradas y dos movimientos de venta (FEFO consumió los dos lotes); el
        // intento fallido no dejó movimientos y el reintento no duplicó la venta.
        assertThat(movements.count()).isEqualTo(4);
        BigDecimal existencia = lots.findByProductIdOrderByIdAsc(producto.id).stream()
            .map(lote -> lote.quantity)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(existencia).isEqualByComparingTo("4");
    }

    @Test
    @DisplayName("OpenAPI documenta la cabecera Idempotency-Key y el 201 de POST /sales")
    void openApiDocumentaLaIdempotencia() throws Exception {
        MvcResult docs = mvc.perform(get("/v3/api-docs").with(user("vendedor").roles("VENTAS")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.paths['/api/v1/sales'].post.responses['201']").exists())
            .andReturn();

        List<Map<String, Object>> parametros = JsonPath.read(
            docs.getResponse().getContentAsString(), "$.paths['/api/v1/sales'].post.parameters");
        assertThat(parametros)
            .anySatisfy(parametro -> assertThat(parametro)
                .containsEntry("name", "Idempotency-Key")
                .containsEntry("in", "header"));
    }

    @Test
    @DisplayName("GET /reconciliation exige ADMIN y detecta un lote sin respaldo en movimientos")
    void conciliacionDeStock() throws Exception {
        Product producto = producto("API-007", "Almendra auditoría", "kg", "0", "1000");
        Location bodega = ubicacion("Bodega auditoría");
        Lot lote = recibir(producto, bodega, "LOTE-API-7", "10", clock.today().plusDays(30));

        mvc.perform(get("/api/v1/reconciliation").with(user("vendedor").roles("VENTAS")))
            .andExpect(status().isForbidden())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.error").value("no_autorizado"));

        mvc.perform(get("/api/v1/reconciliation").with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.consistent").value(true))
            .andExpect(jsonPath("$.checkedLots").value(1))
            .andExpect(jsonPath("$.discrepancies", empty()));

        // Simula una escritura manual que no dejó su movimiento: la auditoría debe verla.
        lote.quantity = lote.quantity.add(new BigDecimal("2"));
        lots.saveAndFlush(lote);

        mvc.perform(get("/api/v1/reconciliation").with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.consistent").value(false))
            .andExpect(jsonPath("$.checkedLots").value(1))
            .andExpect(jsonPath("$.discrepancies", hasSize(1)))
            .andExpect(jsonPath("$.discrepancies[0].lotId").value(lote.id))
            .andExpect(jsonPath("$.discrepancies[0].lotCode").value("LOTE-API-7"));
    }

    @Test
    @DisplayName("GET /products?locationId acota los totales de stock a la ubicación sin cambiar el contrato")
    void productosFiltradosPorUbicacion() throws Exception {
        Product soloA = producto("API-LOC-A", "Almendra solo A API", "kg", "1", "1000");
        Product soloB = producto("API-LOC-B", "Nuez solo B API", "kg", "1", "2000");
        Product ambas = producto("API-LOC-AB", "Ciruela ambas API", "kg", "1", "3000");
        Location sala = ubicacion("Sala API A");
        Location resguardo = ubicacion("Resguardo API B");
        recibir(soloA, sala, "API-LA", "5", clock.today().plusDays(20));
        recibir(soloB, resguardo, "API-LB", "7", clock.today().plusDays(20));
        recibir(ambas, sala, "API-LABA", "2", clock.today().plusDays(20));
        recibir(ambas, resguardo, "API-LABB", "3", clock.today().plusDays(20));

        // Orden por nombre: Almendra (solo A), Ciruela (A+B), Nuez (solo B).
        mvc.perform(get("/api/v1/products").param("locationId", resguardo.id.toString())
                .with(user("vendedor").roles("VENTAS")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(3))
            .andExpect(jsonPath("$.items[0].availableStock").value(0.0))
            .andExpect(jsonPath("$.items[0].status").value("AGOTADO"))
            .andExpect(jsonPath("$.items[0].locations").value(""))
            .andExpect(jsonPath("$.items[1].availableStock").value(3.0))
            .andExpect(jsonPath("$.items[1].physicalStock").value(3.0))
            .andExpect(jsonPath("$.items[1].locations").value("Resguardo API B"))
            .andExpect(jsonPath("$.items[2].availableStock").value(7.0))
            .andExpect(jsonPath("$.items[2].locations").value("Resguardo API B"));

        // Sin el parámetro el contrato histórico sigue mostrando la suma de ubicaciones.
        mvc.perform(get("/api/v1/products").with(user("vendedor").roles("VENTAS")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(3))
            .andExpect(jsonPath("$.items[1].availableStock").value(5.0))
            .andExpect(jsonPath("$.items[1].locations").value("Resguardo API B · Sala API A"));

        mvc.perform(get("/api/v1/products").param("locationId", "999999").with(user("vendedor").roles("VENTAS")))
            .andExpect(status().isNotFound())
            .andExpect(content().contentTypeCompatibleWith(PROBLEM_JSON))
            .andExpect(jsonPath("$.detail").value("Ubicación no encontrada."));
    }

    @Test
    @DisplayName("OpenAPI 3 está en /v3/api-docs con metadatos y Swagger UI en /swagger-ui.html")
    void documentacionOpenApi() throws Exception {
        mvc.perform(get("/v3/api-docs").with(user("vendedor").roles("VENTAS")))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.openapi").value(startsWith("3.")))
            .andExpect(jsonPath("$.info.title").value("Emporio API"))
            .andExpect(jsonPath("$.info.version").value("3.0.0"))
            .andExpect(jsonPath("$.info.description", containsString("Emporio")))
            .andExpect(jsonPath("$.paths['/api/v1/products']").exists())
            .andExpect(jsonPath("$.paths['/api/v1/products/{id}']").exists())
            .andExpect(jsonPath("$.paths['/api/v1/sales']").exists())
            .andExpect(jsonPath("$.paths['/api/v1/reconciliation']").exists())
            // paths-to-match deja fuera las pantallas MVC: el contrato es solo /api/v1/**.
            .andExpect(jsonPath("$.paths['/productos']").doesNotExist())
            // El token CSRF es un argumento de framework, no un parámetro público.
            .andExpect(jsonPath("$.paths['/api/v1/csrf'].get.parameters").doesNotExist());

        // La documentación exige sesión: el navegador va al login y un cliente JSON recibe 401.
        mvc.perform(get("/v3/api-docs"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrlPattern("**/login"));

        mvc.perform(get("/v3/api-docs").accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isUnauthorized())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.error").value("no_autenticado"));

        mvc.perform(get("/swagger-ui.html").with(user("vendedor").roles("VENTAS")))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/swagger-ui/index.html"));

        mvc.perform(get("/swagger-ui/index.html").with(user("vendedor").roles("VENTAS")))
            .andExpect(status().isOk())
            // Cadena propia de documentación: estilos en línea de Swagger UI permitidos.
            .andExpect(header().string("Content-Security-Policy", containsString("'unsafe-inline'")))
            .andExpect(content().string(containsString("Swagger UI")));
    }

    @Test
    @DisplayName("GET /products con locationId y status filtra por el stock de esa ubicación")
    void productosConLocationIdYStatusFiltraPorEsaUbicacion() throws Exception {
        Location sala = ubicacion("Sala Filtro");
        Location bodega = ubicacion("Bodega Filtro");
        Product soloSala = producto("LOC-SALA", "Nuez solo sala", "kg", "2", "1500");
        Product soloBodega = producto("LOC-BOD", "Almendra solo bodega", "kg", "2", "2000");
        recibir(soloSala, sala, "L-LOC-1", "10", clock.today().plusDays(30));
        recibir(soloBodega, bodega, "L-LOC-2", "10", clock.today().plusDays(30));

        // En bodega solo 'soloBodega' tiene stock NORMAL; 'soloSala' está AGOTADO allí.
        mvc.perform(get("/api/v1/products")
                .param("locationId", bodega.id.toString())
                .param("status", "NORMAL")
                .with(user("vendedor").roles("VENTAS")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].sku").value("LOC-BOD"))
            .andExpect(jsonPath("$.items[0].status").value("NORMAL"));

        mvc.perform(get("/api/v1/products")
                .param("locationId", bodega.id.toString())
                .param("status", "AGOTADO")
                .with(user("vendedor").roles("VENTAS")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].sku").value("LOC-SALA"))
            .andExpect(jsonPath("$.items[0].status").value("AGOTADO"));
    }

    private static String ventaJson(Location ubicacion, Product producto, String cantidad, String pago) {
        return """
            {"locationId": %d, "paymentMethod": "%s",
             "items": [{"productId": %d, "quantity": %s}]}
            """.formatted(ubicacion.id, pago, producto.id, cantidad);
    }

    /** POST de venta como VENTAS con CSRF y, si se indica, la cabecera de idempotencia. */
    private static MockHttpServletRequestBuilder ventaApi(Location ubicacion, Product producto,
                                                          String cantidad, String pago, String clave) {
        MockHttpServletRequestBuilder peticion = post("/api/v1/sales")
            .with(user("vendedor").roles("VENTAS"))
            .with(csrf())
            .contentType(MediaType.APPLICATION_JSON)
            .content(ventaJson(ubicacion, producto, cantidad, pago));
        return clave == null ? peticion : peticion.header("Idempotency-Key", clave);
    }
}

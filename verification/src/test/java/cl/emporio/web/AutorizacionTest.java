package cl.emporio.web;

import cl.emporio.api.ApiInventoryController;
import cl.emporio.controller.EmporioController;
import cl.emporio.controller.Forms;
import cl.emporio.model.Lot;
import cl.emporio.model.Product;
import cl.emporio.model.Sale;
import cl.emporio.model.Supplier;
import cl.emporio.security.PaginaLoginBloqueadoController;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Auditoría de autorización de toda la aplicación.
 *
 * <p>La tabla {@link #RUTAS} declara, para cada {@code @RequestMapping} de los controladores,
 * el rol que define el negocio. La prueba de reflexión falla si aparece una ruta nueva (o se
 * elimina una existente) sin actualizar la tabla, que es el contrato que este test protege.
 * Las pruebas parametrizadas comprueban el comportamiento real: VENTAS recibe 403 en las
 * rutas ADMIN y un anónimo va al login en todo lo que no es público.</p>
 *
 * <p>Criterio de negocio: ADMIN crea y modifica catálogo, usuarios, ubicaciones, proveedores,
 * parámetros, reportes/exportaciones, calidad de lote y anulación de ventas. VENTAS vende y
 * consulta catálogo, stock, alertas, bodega, historial y comprobantes. Las rutas que no
 * encajan en ninguno de los dos grupos se dejan como estaban y se explican en el informe.</p>
 */
@DisplayName("Autorización por ruta")
class AutorizacionTest extends WebTestSupport {

    private enum Rol {
        PUBLICO,
        AUTENTICADO,
        ADMIN
    }

    private record Ruta(String metodo, String patron, Rol rol) {
        String clave() {
            return metodo + " " + patron;
        }
    }

    /**
     * Tabla completa de rutas de {@link EmporioController}, {@link PaginaLoginBloqueadoController}
     * y {@link ApiInventoryController}. Si agregas una ruta, declárala aquí con su rol:
     * la prueba {@link #todaRutaDeclaraSuRol()} falla a propósito si no lo haces.
     */
    private static final List<Ruta> RUTAS = List.of(
        ruta("GET", "/login", Rol.PUBLICO),
        ruta("GET", "/login/bloqueado", Rol.PUBLICO),
        ruta("GET", "/mi-cuenta", Rol.AUTENTICADO),
        ruta("POST", "/mi-cuenta/clave", Rol.AUTENTICADO),
        ruta("GET", "/", Rol.AUTENTICADO),
        ruta("GET", "/productos", Rol.AUTENTICADO),
        ruta("GET", "/productos/{id}", Rol.AUTENTICADO),
        ruta("GET", "/productos/nuevo", Rol.ADMIN),
        ruta("GET", "/productos/{id}/editar", Rol.ADMIN),
        ruta("POST", "/productos/nuevo", Rol.ADMIN),
        ruta("POST", "/productos/{id}/editar", Rol.ADMIN),
        ruta("POST", "/productos/{id}/estado", Rol.ADMIN),
        ruta("GET", "/entradas/nueva", Rol.ADMIN),
        ruta("POST", "/entradas/nueva", Rol.ADMIN),
        ruta("GET", "/bodega", Rol.AUTENTICADO),
        ruta("POST", "/bodega/trasladar", Rol.ADMIN),
        ruta("POST", "/bodega/ajustar", Rol.ADMIN),
        ruta("POST", "/bodega/calidad", Rol.ADMIN),
        ruta("GET", "/alertas", Rol.AUTENTICADO),
        ruta("GET", "/movimientos", Rol.AUTENTICADO),
        ruta("GET", "/ventas", Rol.AUTENTICADO),
        ruta("GET", "/ventas/nueva", Rol.AUTENTICADO),
        ruta("POST", "/ventas/nueva", Rol.AUTENTICADO),
        ruta("GET", "/ventas/{id}", Rol.AUTENTICADO),
        ruta("POST", "/ventas/{id}/anular", Rol.ADMIN),
        ruta("GET", "/ubicaciones", Rol.ADMIN),
        ruta("GET", "/ubicaciones/{id}/editar", Rol.ADMIN),
        ruta("POST", "/ubicaciones", Rol.ADMIN),
        ruta("GET", "/proveedores", Rol.ADMIN),
        ruta("GET", "/proveedores/{id}/editar", Rol.ADMIN),
        ruta("POST", "/proveedores", Rol.ADMIN),
        ruta("GET", "/usuarios", Rol.ADMIN),
        ruta("POST", "/usuarios", Rol.ADMIN),
        ruta("GET", "/reportes/inventario.csv", Rol.ADMIN),
        // API REST versionada (/api/v1). La lectura y la venta son el uso diario de
        // VENTAS; la conciliación de stock es una operación de administración.
        ruta("GET", "/api/v1/products", Rol.AUTENTICADO),
        ruta("GET", "/api/v1/products/{id}", Rol.AUTENTICADO),
        ruta("GET", "/api/v1/alerts", Rol.AUTENTICADO),
        ruta("GET", "/api/v1/sales", Rol.AUTENTICADO),
        ruta("POST", "/api/v1/sales", Rol.AUTENTICADO),
        ruta("GET", "/api/v1/movements", Rol.AUTENTICADO),
        ruta("GET", "/api/v1/csrf", Rol.AUTENTICADO),
        ruta("GET", "/api/v1/reconciliation", Rol.ADMIN)
    );

    private static Ruta ruta(String metodo, String patron, Rol rol) {
        return new Ruta(metodo, patron, rol);
    }

    @Test
    @DisplayName("Toda ruta del código está declarada con un rol; una ruta nueva sin declarar hace fallar la prueba")
    void todaRutaDeclaraSuRol() {
        Set<String> declaradas = RUTAS.stream()
            .map(Ruta::clave)
            .collect(Collectors.toCollection(TreeSet::new));

        assertThat(declaradas)
            .as("La tabla de rutas no debe tener entradas duplicadas")
            .hasSize(RUTAS.size());

        assertThat(rutasDelCodigo())
            .as("Agregaste o quitaste una ruta sin actualizar la tabla de roles de AutorizacionTest: "
                + "declara el método, la ruta y su rol (PUBLICO, AUTENTICADO o ADMIN)")
            .containsExactlyInAnyOrderElementsOf(declaradas);
    }

    @Test
    @DisplayName("Las rutas públicas responden sin sesión")
    void rutasPublicasRespondenSinSesion() throws Exception {
        mvc.perform(get("/login"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Ingresar")));
        mvc.perform(get("/login/bloqueado"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Demasiados intentos fallidos")));
    }

    static Stream<Arguments> rutasNoPublicas() {
        return RUTAS.stream()
            .filter(ruta -> ruta.rol() != Rol.PUBLICO)
            .map(ruta -> Arguments.of(ruta.metodo(), ruta.patron()));
    }

    @ParameterizedTest(name = "{0} {1} sin sesión exige autenticación")
    @MethodSource("rutasNoPublicas")
    @DisplayName("Toda ruta no pública exige sesión; la API responde JSON 401")
    void sinSesionRedirigeAlLogin(String metodo, String patron) throws Exception {
        if (patron.startsWith("/api/v1/")) {
            // La API versionada nunca redirige a una página HTML: un cliente HTTP debe
            // poder distinguir la falta de sesión de un error de permisos.
            mvc.perform(peticion(metodo, concreta(patron)))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.error").value("no_autenticado"));
            return;
        }
        mvc.perform(peticion(metodo, concreta(patron)))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrlPattern("**/login"));
    }

    static Stream<Arguments> rutasAdministrativas() {
        return RUTAS.stream()
            .filter(ruta -> ruta.rol() == Rol.ADMIN)
            .map(ruta -> Arguments.of(ruta.metodo(), ruta.patron()));
    }

    @ParameterizedTest(name = "{0} {1} devuelve 403 a VENTAS")
    @MethodSource("rutasAdministrativas")
    @WithMockUser(username = "vendedor", roles = "VENTAS")
    @DisplayName("VENTAS recibe 403 en todas las rutas ADMIN; la API responde JSON")
    void ventasRecibe403EnRutasAdministrativas(String metodo, String patron) throws Exception {
        if (patron.startsWith("/api/v1/")) {
            mvc.perform(peticion(metodo, concreta(patron)))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.error").value("no_autorizado"));
            return;
        }
        mvc.perform(peticion(metodo, concreta(patron)))
            .andExpect(status().isForbidden())
            .andExpect(content().string(containsString("No tienes permiso")));
    }

    @Test
    @DisplayName("El CSV de inventario es solo para ADMIN: VENTAS 403 y ADMIN 200")
    void csvDeInventarioSoloParaAdministracion() throws Exception {
        mvc.perform(get("/reportes/inventario.csv")
                .with(user("vendedor").roles("VENTAS")))
            .andExpect(status().isForbidden())
            .andExpect(content().string(containsString("No tienes permiso")));

        mvc.perform(get("/reportes/inventario.csv")
                .with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, containsString("inventario-")))
            .andExpect(content().contentTypeCompatibleWith(new MediaType("text", "csv")))
            .andExpect(content().string(containsString("Código;Producto")));
    }

    @Test
    @DisplayName("Un cliente que pide JSON recibe el error de autorización en JSON, no un 404 ni un 500")
    void csvDenegadoComoJson() throws Exception {
        // Convención vigente de la aplicación (ver docs/SEGURIDAD.md): el navegador recibe
        // 403 con la página propia y un cliente que pide JSON recibe el error en JSON (401),
        // no un 404 ni un 500.
        mvc.perform(get("/reportes/inventario.csv")
                .accept(MediaType.APPLICATION_JSON)
                .with(user("vendedor").roles("VENTAS")))
            .andExpect(status().isUnauthorized())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.error").value("no_autorizado"));
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    @DisplayName("ADMIN abre todas las pantallas de administración y descarga el CSV")
    void administradorAbreLasPantallasDeAdministracion() throws Exception {
        Product producto = producto("AUTZ-GET", "Almendra de auditoría", "kg", "1", "1200");
        var ubicacion = ubicacion("Bodega de auditoría");
        Supplier proveedor = proveedor("Proveedor de auditoría");

        for (String ruta : List.of(
            "/productos/nuevo",
            "/productos/" + producto.id + "/editar",
            "/entradas/nueva",
            "/ubicaciones",
            "/ubicaciones/" + ubicacion.id + "/editar",
            "/proveedores",
            "/proveedores/" + proveedor.id + "/editar",
            "/usuarios")) {
            mvc.perform(get(ruta)).andExpect(status().isOk());
        }

        mvc.perform(get("/reportes/inventario.csv"))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, containsString("inventario-")))
            .andExpect(content().contentTypeCompatibleWith(new MediaType("text", "csv")))
            .andExpect(content().string(containsString("Código;Producto")));
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    @DisplayName("ADMIN completa las acciones administrativas con 302 y ninguna queda sobrebloqueada")
    void administradorEjecutaLasAccionesAdministrativas() throws Exception {
        users.findByUsernameIgnoreCase("autz-vendedor").ifPresent(users::delete);

        Product producto = producto("AUTZ-POST", "Nuez de auditoría", "kg", "1", "1500");
        var bodega = ubicacion("Bodega POST");
        var sala = ubicacion("Sala POST");
        Supplier proveedor = proveedor("Proveedor POST");
        recibir(producto, bodega, "LOTE-POST-0", "10", clock.today().plusDays(30));

        mvc.perform(post("/productos/nuevo").with(csrf())
                .param("sku", "AUTZ-NUEVO")
                .param("name", "Producto nuevo POST")
                .param("category", "Frutos secos")
                .param("unit", "kg")
                .param("minimumStock", "0")
                .param("salePrice", "1000")
                .param("description", "Creado por la prueba de autorización"))
            .andExpect(status().is3xxRedirection());

        mvc.perform(post("/productos/" + producto.id + "/editar").with(csrf())
                .param("sku", producto.sku)
                .param("name", "Nuez de auditoría actualizada")
                .param("category", producto.category)
                .param("unit", producto.unit)
                .param("minimumStock", "1")
                .param("salePrice", "1600")
                .param("description", "Editado por la prueba de autorización"))
            .andExpect(status().is3xxRedirection());

        mvc.perform(post("/entradas/nueva").with(csrf())
                .param("productId", producto.id.toString())
                .param("locationId", bodega.id.toString())
                .param("supplierId", proveedor.id.toString())
                .param("code", "LOTE-POST-1")
                .param("quantity", "5")
                .param("unitCost", "500")
                .param("receivedOn", clock.today().toString())
                .param("expiresOn", clock.today().plusDays(30).toString())
                .param("quality", "APTO")
                .param("reason", "Recepción de la prueba de autorización"))
            .andExpect(status().is3xxRedirection());

        List<Lot> lotes = lots.findByProductIdOrderByIdAsc(producto.id);
        Lot lote = lotes.get(lotes.size() - 1);

        mvc.perform(post("/bodega/trasladar").with(csrf())
                .param("lotId", lote.id.toString())
                .param("destinationId", sala.id.toString())
                .param("quantity", "1")
                .param("reason", "Traslado de la prueba de autorización"))
            .andExpect(status().is3xxRedirection());

        mvc.perform(post("/bodega/ajustar").with(csrf())
                .param("lotId", lote.id.toString())
                .param("counted", "3")
                .param("reason", "Conteo de la prueba de autorización"))
            .andExpect(status().is3xxRedirection());

        mvc.perform(post("/bodega/calidad").with(csrf())
                .param("lotId", lote.id.toString())
                .param("quality", "RETENIDO")
                .param("reason", "Calidad de la prueba de autorización"))
            .andExpect(status().is3xxRedirection());

        mvc.perform(post("/ubicaciones").with(csrf())
                .param("name", "Bodega nueva POST")
                .param("description", "Pasillo de la prueba de autorización"))
            .andExpect(status().is3xxRedirection());

        mvc.perform(post("/proveedores").with(csrf())
                .param("name", "Proveedor nuevo POST")
                .param("contact", "Contacto de la prueba")
                .param("phone", "+56 9 0000 0000")
                .param("notes", "Alta desde la prueba de autorización"))
            .andExpect(status().is3xxRedirection());

        mvc.perform(post("/usuarios").with(csrf())
                .param("username", "autz-vendedor")
                .param("displayName", "Vendedor de auditoría")
                .param("password", CLAVE_PRUEBA)
                .param("role", "VENTAS"))
            .andExpect(status().is3xxRedirection());

        Sale venta = vender(bodega, producto, "1");
        mvc.perform(post("/ventas/" + venta.id + "/anular").with(csrf())
                .param("reason", "Anulación de la prueba de autorización"))
            .andExpect(status().is3xxRedirection());

        Product archivable = producto("AUTZ-ARCH", "Producto archivable", "kg", "0", "100");
        mvc.perform(post("/productos/" + archivable.id + "/estado").with(csrf()))
            .andExpect(status().is3xxRedirection());

        assertThat(users.findByUsernameIgnoreCase("autz-vendedor")).isPresent();
    }

    private Supplier proveedor(String nombre) {
        Forms.SupplierForm form = new Forms.SupplierForm();
        form.name = nombre;
        form.contact = "Contacto de auditoría";
        form.phone = "+56 9 1234 5678";
        form.notes = "Proveedor creado por la prueba de autorización";
        return inventory.saveSupplier(null, form);
    }

    private static String concreta(String patron) {
        return patron.replace("{id}", "1");
    }

    private static MockHttpServletRequestBuilder peticion(String metodo, String ruta) {
        return switch (metodo) {
            case "GET" -> get(ruta);
            case "POST" -> post(ruta).with(csrf());
            default -> throw new IllegalArgumentException("Método HTTP no contemplado en la prueba: " + metodo);
        };
    }

    /**
     * Enumera los {@code @RequestMapping} reales (incluidas las anotaciones compuestas como
     * {@code @GetMapping}) de los dos controladores MVC. No usa el contexto de Spring para que
     * el fallo señale el código y no una configuración de la cadena de filtros.
     */
    private static Set<String> rutasDelCodigo() {
        Set<String> rutas = new TreeSet<>();
        for (Class<?> controlador : List.of(EmporioController.class, PaginaLoginBloqueadoController.class,
                ApiInventoryController.class)) {
            RequestMapping deClase = AnnotatedElementUtils.findMergedAnnotation(controlador, RequestMapping.class);
            String prefijo = deClase == null || deClase.value().length == 0 ? "" : deClase.value()[0];
            for (Method metodo : controlador.getDeclaredMethods()) {
                RequestMapping mapeo = AnnotatedElementUtils.findMergedAnnotation(metodo, RequestMapping.class);
                if (mapeo == null) continue;
                String[] patrones = mapeo.value().length > 0 ? mapeo.value() : mapeo.path();
                if (patrones.length == 0) patrones = new String[]{""};
                String verbo = mapeo.method().length == 0 ? "CUALQUIERA"
                    : Stream.of(mapeo.method()).map(RequestMethod::name).collect(Collectors.joining("|"));
                for (String patron : patrones) {
                    rutas.add(verbo + " " + prefijo + patron);
                }
            }
        }
        return rutas;
    }
}

package cl.emporio.web;

import cl.emporio.model.AppUser;
import cl.emporio.model.Location;
import cl.emporio.model.Lot;
import cl.emporio.model.Product;
import cl.emporio.repository.LotRepository;
import cl.emporio.repository.LocationRepository;
import cl.emporio.repository.MovementRepository;
import cl.emporio.repository.ProductRepository;
import cl.emporio.repository.SaleLineRepository;
import cl.emporio.repository.SaleRepository;
import cl.emporio.repository.SupplierRepository;
import cl.emporio.repository.UserRepository;
import cl.emporio.service.BusinessClock;
import cl.emporio.service.InventoryService;
import cl.emporio.service.command.LocationCommand;
import cl.emporio.service.command.ProductCommand;
import cl.emporio.service.command.ReceiveLotCommand;
import cl.emporio.service.command.SaleLineInput;
import cl.emporio.service.command.SellCommand;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Regresión de accesibilidad e integridad de los assets HTML del Emporio.
 *
 * <p>Se ejecuta contra el servidor embebido real (Tomcat en puerto aleatorio) con una
 * sesión ADMIN autenticada por el formulario de login, igual que lo haría un navegador:
 * así se valida el HTML que Thymeleaf entrega de verdad y no el árbol de MockMvc.</p>
 *
 * <p>Cubre tres contratos:</p>
 * <ol>
 *   <li>las páginas clave responden 200 con {@code lang="es"}, {@code <title>} no vacío y
 *       una región principal ({@code <main id="contenido">}) con al menos un {@code <h1>};</li>
 *   <li>toda referencia {@code href}/{@code src} a {@code /assets/...} encontrada en el
 *       HTML renderizado responde 200 con el tipo de contenido correcto, es decir, no hay
 *       enlaces CSS/JS/SVG/imagen rotos;</li>
 *   <li>los formularios clave (login, productos, ventas, bodega y cambio de clave)
 *       asocian cada control visible con un {@code <label for="...">} y los formularios
 *       POST incluyen el campo oculto {@code _csrf}.</li>
 * </ol>
 *
 * <p>Nota sobre {@code /mi-cuenta/clave}: el controlador solo declara
 * {@code POST /mi-cuenta/clave}; no existe una página GET en esa dirección. El formulario
 * de cambio de clave se sirve en {@code /mi-cuenta} (verificado como página clave) y aquí
 * se comprueba que un GET a la acción responde 405 en lugar de 200 o 500.</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DisplayName("Accesibilidad e integridad de los assets HTML")
class AccessibilityWebTest {

    private static final String USUARIO = "accesibilidad-admin";
    private static final String CLAVE = "Clave-Accesibilidad-123";
    private static final String USUARIO_VENTAS = "accesibilidad-ventas";
    private static final String CLAVE_VENTAS = "Clave-Ventas-Accesibilidad-123";

    /** Páginas clave del sistema: acceso, navegación diaria y administración. */
    private static final List<String> PAGINAS = List.of(
        "/login", "/", "/productos", "/bodega", "/ventas", "/alertas",
        "/movimientos", "/ubicaciones", "/proveedores", "/usuarios", "/mi-cuenta");

    /** Páginas que hospedan los formularios clave del negocio. */
    private static final List<String> PAGINAS_DE_FORMULARIO = List.of(
        "/login", "/productos", "/productos/nuevo", "/ventas/nueva",
        "/bodega", "/entradas/nueva", "/mi-cuenta");

    private static final Pattern CSRF = Pattern.compile("name=\"_csrf\"[^>]*value=\"([^\"]+)\"");
    private static final Pattern FORMULARIO = Pattern.compile("(?is)<form\\b([^>]*)>(.*?)</form>");
    private static final Pattern ETIQUETA = Pattern.compile("(?is)<label\\b([^>]*)>");
    private static final Pattern CONTROL = Pattern.compile("(?is)<(input|select|textarea)\\b([^>]*)>");
    private static final Pattern ATRIBUTO = Pattern.compile("([a-zA-Z_:][-a-zA-Z0-9_:.]*)\\s*=\\s*\"([^\"]*)\"");
    private static final Pattern ASSET = Pattern.compile("(?:href|src)=\"(/assets/[^\"]+)\"");
    private static final Pattern TITULO = Pattern.compile("(?is)<title[^>]*>\\s*(.*?)\\s*</title>");

    /** Acción esperada y página que la publica, para que el formulario no desaparezca en silencio. */
    private record FormularioEsperado(String ruta, String... acciones) {
        Set<String> accionesEsperadas() {
            return Set.of(acciones);
        }
    }

    private static final List<FormularioEsperado> FORMULARIOS_CLAVE = List.of(
        new FormularioEsperado("/login", "/login"),
        // El buscador de productos es GET (sin CSRF); el alta de producto es POST.
        new FormularioEsperado("/productos", "/productos"),
        new FormularioEsperado("/productos/nuevo", "/productos/nuevo"),
        new FormularioEsperado("/ventas/nueva", "/ventas/nueva"),
        // Bodega: filtro de existencias y las tres acciones por lote.
        new FormularioEsperado("/bodega", "/bodega", "/bodega/trasladar", "/bodega/ajustar", "/bodega/calidad"),
        new FormularioEsperado("/entradas/nueva", "/entradas/nueva"),
        new FormularioEsperado("/mi-cuenta", "/mi-cuenta/clave"));

    @LocalServerPort private int puerto;
    @Autowired private InventoryService inventory;
    @Autowired private BusinessClock clock;
    @Autowired private ProductRepository products;
    @Autowired private LotRepository lots;
    @Autowired private LocationRepository locations;
    @Autowired private SupplierRepository suppliers;
    @Autowired private SaleRepository sales;
    @Autowired private SaleLineRepository saleLines;
    @Autowired private MovementRepository movements;
    @Autowired private UserRepository users;
    @Autowired private PasswordEncoder passwords;
    @Autowired private PlatformTransactionManager transactions;

    private HttpClient cliente;
    private Product productoPrueba;
    private Lot lotePrueba;

    @BeforeEach
    void prepararDatos() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            movements.deleteAllInBatch();
            saleLines.deleteAllInBatch();
            sales.deleteAllInBatch();
            lots.deleteAllInBatch();
            products.deleteAllInBatch();
            locations.deleteAllInBatch();
            suppliers.deleteAllInBatch();
        });
        crearUsuario(USUARIO, "Cuenta de accesibilidad", CLAVE, "ADMIN");
        crearUsuario(USUARIO_VENTAS, "Cuenta de ventas de accesibilidad", CLAVE_VENTAS, "VENTAS");
        // Datos mínimos para que las tablas, los selectores y las filas de detalle se
        // rendericen con contenido real (bodega necesita un lote y dos ubicaciones).
        Product guardado = inventory.saveProduct(new ProductCommand(null, "ACC-01", "Almendras de prueba",
            "Frutos secos", "kg", new BigDecimal("1"), new BigDecimal("1200"), ""));
        productoPrueba = guardado;

        Location sala = ubicacion("Sala principal", "Junto al mesón");
        ubicacion("Refrigeración", "Cámara de frío");

        lotePrueba = inventory.receive(new ReceiveLotCommand(guardado.id, sala.id, null, "ACC-LOTE-1",
            new BigDecimal("10"), new BigDecimal("800"), clock.today(), clock.today().plusDays(20),
            "APTO", "Recepción de prueba de accesibilidad", USUARIO));

        inventory.sell(new SellCommand(sala.id,
            List.of(new SaleLineInput(guardado.id, new BigDecimal("1"))), "EFECTIVO", USUARIO));

        cliente = nuevoCliente();
    }

    @AfterEach
    void limpiarCuentaDePrueba() {
        // La base H2 es compartida por las clases de prueba del mismo JVM: no dejar las
        // cuentas de esta suite para no alterar otras pruebas.
        users.findByUsernameIgnoreCase(USUARIO).ifPresent(users::delete);
        users.findByUsernameIgnoreCase(USUARIO_VENTAS).ifPresent(users::delete);
    }

    @Test
    @DisplayName("Las páginas clave responden 200 con lang=\"es\", <title> y <main> con <h1>")
    void paginasClaveConEstructuraAccesible() throws Exception {
        iniciarSesion();

        for (String ruta : PAGINAS) {
            HttpResponse<String> respuesta = get(ruta);
            String html = respuesta.body();

            assertThat(respuesta.statusCode()).as("estado HTTP de %s", ruta).isEqualTo(200);
            assertThat(respuesta.headers().firstValue("Content-Type").orElse(""))
                .as("Content-Type de %s", ruta).startsWith("text/html");
            assertThat(html).as("idioma declarado en %s", ruta)
                .containsPattern("(?i)<html[^>]*\\blang=\"es(?:-[A-Za-z]+)?\"");

            Matcher titulo = TITULO.matcher(html);
            assertThat(titulo.find()).as("<title> presente en %s", ruta).isTrue();
            assertThat(titulo.group(1)).as("título no vacío en %s", ruta)
                .isNotBlank().contains("Emporio");

            assertThat(html).as("región principal en %s", ruta)
                .containsPattern("(?is)<main[^>]*id=\"contenido\"");
            assertThat(html).as("encabezado <h1> en %s", ruta)
                .containsPattern("(?is)<h1[^>]*>\\s*\\S");
        }
    }

    @Test
    @DisplayName("VENTAS no ve los enlaces de exportación CSV; ADMIN sí los ve")
    void ventasNoVeEnlacesDeExportacion() throws Exception {
        iniciarSesion();
        for (String ruta : List.of("/productos", "/alertas")) {
            assertThat(get(ruta).body())
                .as("ADMIN debe ver el enlace al CSV de inventario en %s", ruta)
                .contains("/reportes/inventario.csv");
        }

        HttpClient vendedor = nuevoCliente();
        iniciarSesion(vendedor, USUARIO_VENTAS, CLAVE_VENTAS);
        for (String ruta : List.of("/productos", "/alertas")) {
            HttpResponse<String> respuesta = get(vendedor, ruta);
            assertThat(respuesta.statusCode())
                .as("estado HTTP de %s con rol VENTAS", ruta).isEqualTo(200);
            assertThat(respuesta.body())
                .as("VENTAS no debe ver el enlace al CSV de inventario en %s", ruta)
                .doesNotContain("/reportes/inventario.csv");
        }
    }

    @Test
    @DisplayName("El enlace \"Imprimir etiqueta\" aparece para ADMIN y VENTAS en bodega y detalle")
    void enlaceImprimirEtiquetaVisibleParaRolesAutorizados() throws Exception {
        iniciarSesion();
        for (String ruta : List.of("/bodega", "/productos/" + productoPrueba.id)) {
            HttpResponse<String> respuesta = get(ruta);
            assertThat(respuesta.statusCode()).as("estado HTTP de %s para ADMIN", ruta).isEqualTo(200);
            assertThat(respuesta.body()).as("enlace de etiqueta en %s para ADMIN", ruta)
                .contains("Imprimir etiqueta")
                .contains("/bodega/lotes/" + lotePrueba.id + "/etiqueta");
        }

        HttpClient vendedor = nuevoCliente();
        iniciarSesion(vendedor, USUARIO_VENTAS, CLAVE_VENTAS);
        for (String ruta : List.of("/bodega", "/productos/" + productoPrueba.id)) {
            HttpResponse<String> respuesta = get(vendedor, ruta);
            assertThat(respuesta.statusCode()).as("estado HTTP de %s para VENTAS", ruta).isEqualTo(200);
            assertThat(respuesta.body()).as("enlace de etiqueta en %s para VENTAS", ruta)
                .contains("Imprimir etiqueta")
                .contains("/bodega/lotes/" + lotePrueba.id + "/etiqueta");
        }
    }

    @Test
    @DisplayName("/mi-cuenta sirve el formulario de clave; /mi-cuenta/clave solo admite POST (405)")
    void paginaMiCuentaYAccionDeClave() throws Exception {
        iniciarSesion();

        HttpResponse<String> cuenta = get("/mi-cuenta");
        assertThat(cuenta.statusCode()).isEqualTo(200);
        assertThat(cuenta.body())
            .contains("action=\"/mi-cuenta/clave\"")
            .contains("name=\"_csrf\"")
            .contains("id=\"currentPassword\"")
            .contains("id=\"newPassword\"")
            .contains("id=\"confirmation\"");

        // El controlador no declara GET para la acción del formulario: no es una página.
        assertThat(get("/mi-cuenta/clave").statusCode())
            .as("GET /mi-cuenta/clave debe rechazarse con 405, no servir una página")
            .isEqualTo(405);
    }

    @Test
    @DisplayName("Todo asset /assets/... referenciado por el HTML responde 200 y no está roto")
    void assetsReferenciadosResponden200() throws Exception {
        iniciarSesion();

        Set<String> assets = new TreeSet<>();
        for (String ruta : todasLasPaginas()) {
            HttpResponse<String> respuesta = get(ruta);
            assertThat(respuesta.statusCode()).as("estado HTTP de %s", ruta).isEqualTo(200);
            Matcher matcher = ASSET.matcher(respuesta.body());
            while (matcher.find()) {
                assets.add(matcher.group(1));
            }
        }

        // El sistema no usa CDNs: las tres piezas base del layout deben estar referenciadas.
        assertThat(assets).as("assets base referenciados por el layout")
            .contains("/assets/app.css", "/assets/app.js", "/assets/leaf.svg");

        for (String asset : assets) {
            HttpResponse<String> respuesta = getAsset(asset);
            assertThat(respuesta.statusCode()).as("estado HTTP del asset %s", asset).isEqualTo(200);
            assertThat(respuesta.body()).as("contenido no vacío de %s", asset).isNotEmpty();

            String tipoEsperado = tipoEsperado(asset);
            if (!tipoEsperado.isEmpty()) {
                assertThat(respuesta.headers().firstValue("Content-Type").orElse(""))
                    .as("Content-Type de %s", asset).contains(tipoEsperado);
            }
            assertThat(respuesta.body()).as("el asset %s no debe ser una página de error", asset)
                .doesNotContain("No pudimos completar la acción.");
        }
    }

    @Test
    @DisplayName("Los formularios clave etiquetan cada control y protegen los POST con _csrf")
    void formulariosConEtiquetasYCrsrs() throws Exception {
        iniciarSesion();

        for (FormularioEsperado esperado : FORMULARIOS_CLAVE) {
            HttpResponse<String> respuesta = get(esperado.ruta());
            String html = respuesta.body();
            assertThat(respuesta.statusCode()).as("estado HTTP de %s", esperado.ruta()).isEqualTo(200);

            List<Formulario> formularios = formularios(html);
            Set<String> acciones = new LinkedHashSet<>();
            formularios.forEach(formulario -> acciones.add(formulario.accion()));

            assertThat(formularios).as("formularios encontrados en %s", esperado.ruta()).isNotEmpty();
            assertThat(acciones).as("formularios publicados en %s", esperado.ruta())
                .containsAll(esperado.accionesEsperadas());
            assertThat(formularios.stream().filter(Formulario::post)).as("formularios POST en %s", esperado.ruta())
                .isNotEmpty();

            int controlesVisibles = 0;
            for (Formulario formulario : formularios) {
                if (formulario.post()) {
                    assertThat(formulario.interior())
                        .as("token CSRF en %s %s (publicado en %s)",
                            formulario.metodo(), formulario.accion(), esperado.ruta())
                        .containsPattern("(?is)<input[^>]*name=\"_csrf\"[^>]*value=\"[^\"]+\"");
                }
                controlesVisibles += verificarEtiquetas(formulario, esperado.ruta());
            }
            // Una página con formularios sin controles visibles haría pasar el bucle sin
            // comprobar nada; este mínimo evita que la prueba sea vacía.
            assertThat(controlesVisibles).as("controles visibles revisados en %s", esperado.ruta())
                .isPositive();
        }
    }

    @Test
    @DisplayName("Los campos críticos de cada formulario conservan su <label for=\"...\">")
    void etiquetasDeCamposCriticos() throws Exception {
        iniciarSesion();

        Map<String, List<String>> criticos = new LinkedHashMap<>();
        criticos.put("/login", List.of("username", "password"));
        criticos.put("/productos/nuevo", List.of("sku", "name", "category", "unit",
            "minimumStock", "salePrice", "description"));
        criticos.put("/ventas/nueva", List.of("locationId", "payment",
            "sale-product-1", "sale-quantity-1"));
        criticos.put("/entradas/nueva", List.of("productId", "locationId", "code", "quantity",
            "unitCost", "receivedOn", "expiresOn", "quality", "reason"));
        criticos.put("/mi-cuenta", List.of("currentPassword", "newPassword", "confirmation"));

        for (Map.Entry<String, List<String>> pagina : criticos.entrySet()) {
            String html = get(pagina.getKey()).body();
            for (String campo : pagina.getValue()) {
                assertThat(html).as("control %s en %s", campo, pagina.getKey())
                    .contains("id=\"" + campo + "\"");
                assertThat(html).as("<label for=\"%s\"> en %s", campo, pagina.getKey())
                    .contains("<label for=\"" + campo + "\"");
            }
        }
    }

    /** Afirma que cada control visible del formulario tiene su {@code <label for="...">}. */
    private int verificarEtiquetas(Formulario formulario, String ruta) {
        Set<String> destinos = new LinkedHashSet<>();
        Matcher etiquetas = ETIQUETA.matcher(formulario.interior());
        while (etiquetas.find()) {
            String destino = atributos(etiquetas.group(1)).get("for");
            if (destino != null && !destino.isBlank()) {
                destinos.add(destino);
            }
        }

        int visibles = 0;
        Matcher controles = CONTROL.matcher(formulario.interior());
        while (controles.find()) {
            Map<String, String> attrs = atributos(controles.group(2));
            if ("hidden".equalsIgnoreCase(attrs.getOrDefault("type", ""))) {
                continue;
            }
            visibles++;
            String id = attrs.get("id");
            boolean tieneAria = !texto(attrs.get("aria-label")).isBlank()
                || !texto(attrs.get("aria-labelledby")).isBlank();

            if (id == null || id.isBlank()) {
                assertThat(tieneAria)
                    .as("control sin id ni aria-label en %s: %s", ruta, controles.group())
                    .isTrue();
            } else {
                assertThat(destinos.contains(id) || tieneAria)
                    .as("falta <label for=\"%s\"> en %s %s (formulario de %s)",
                        id, formulario.metodo(), formulario.accion(), ruta)
                    .isTrue();
            }
        }
        return visibles;
    }

    private List<Formulario> formularios(String html) {
        List<Formulario> formularios = new java.util.ArrayList<>();
        Matcher matcher = FORMULARIO.matcher(html);
        while (matcher.find()) {
            Map<String, String> attrs = atributos(matcher.group(1));
            formularios.add(new Formulario(
                texto(attrs.get("method")).isBlank() ? "get" : attrs.get("method"),
                texto(attrs.get("action")),
                matcher.group(2)));
        }
        return formularios;
    }

    private static Map<String, String> atributos(String texto) {
        Map<String, String> attrs = new LinkedHashMap<>();
        Matcher matcher = ATRIBUTO.matcher(texto);
        while (matcher.find()) {
            attrs.putIfAbsent(matcher.group(1).toLowerCase(Locale.ROOT), matcher.group(2));
        }
        return attrs;
    }

    private static String texto(String valor) {
        return valor == null ? "" : valor.strip();
    }

    private static String tipoEsperado(String asset) {
        int punto = asset.lastIndexOf('.');
        String extension = punto < 0 ? "" : asset.substring(punto).toLowerCase(Locale.ROOT);
        return switch (extension) {
            case ".css" -> "text/css";
            case ".js" -> "javascript";
            case ".svg" -> "image/svg+xml";
            case ".png" -> "image/png";
            case ".jpg", ".jpeg" -> "image/jpeg";
            case ".webp" -> "image/webp";
            case ".ico" -> "image/x-icon";
            case ".woff2" -> "font/woff2";
            default -> "";
        };
    }

    private List<String> todasLasPaginas() {
        Set<String> rutas = new LinkedHashSet<>(PAGINAS);
        rutas.addAll(PAGINAS_DE_FORMULARIO);
        return List.copyOf(rutas);
    }

    private Location ubicacion(String nombre, String descripcion) {
        return inventory.saveLocation(new LocationCommand(null, nombre, descripcion));
    }

    /** Crea una cuenta con clave conocida para probar el login real de cada rol. */
    private void crearUsuario(String nombre, String descripcion, String clave, String rol) {
        users.findByUsernameIgnoreCase(nombre).ifPresent(users::delete);
        AppUser user = new AppUser();
        user.username = nombre;
        user.displayName = descripcion;
        user.role = rol;
        user.enabled = true;
        user.passwordHash = passwords.encode(clave);
        users.save(user);
    }

    private HttpClient nuevoCliente() {
        return HttpClient.newBuilder()
            .cookieHandler(new CookieManager())
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    }

    private String base() {
        return "http://127.0.0.1:" + puerto;
    }

    private HttpResponse<String> get(String ruta) throws Exception {
        return get(cliente, ruta);
    }

    private HttpResponse<String> get(HttpClient cliente, String ruta) throws Exception {
        return enviar(cliente, peticion(ruta).header("Accept", "text/html,application/xhtml+xml").GET().build());
    }

    private HttpResponse<String> getAsset(String ruta) throws Exception {
        return enviar(peticion(ruta).header("Accept", "text/css,text/javascript,image/svg+xml,*/*;q=0.8")
            .GET().build());
    }

    private HttpRequest.Builder peticion(String ruta) {
        return HttpRequest.newBuilder(URI.create(base() + ruta));
    }

    private HttpResponse<String> enviar(HttpRequest peticion) throws Exception {
        return enviar(cliente, peticion);
    }

    private HttpResponse<String> enviar(HttpClient cliente, HttpRequest peticion) throws Exception {
        return cliente.send(peticion, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> post(String ruta, String cuerpo) throws Exception {
        return post(cliente, ruta, cuerpo);
    }

    private HttpResponse<String> post(HttpClient cliente, String ruta, String cuerpo) throws Exception {
        HttpRequest peticion = peticion(ruta)
            .header("Accept", "text/html,application/xhtml+xml")
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(cuerpo, StandardCharsets.UTF_8))
            .build();
        return enviar(cliente, peticion);
    }

    private void iniciarSesion() throws Exception {
        iniciarSesion(cliente, USUARIO, CLAVE);
    }

    private void iniciarSesion(HttpClient cliente, String usuario, String clave) throws Exception {
        String token = tokenCsrfDe(cliente, "/login");
        HttpResponse<String> login = post(cliente, "/login", "username=" + codificar(usuario)
            + "&password=" + codificar(clave) + "&_csrf=" + codificar(token));
        assertThat(login.statusCode()).as("login de %s", usuario).isEqualTo(302);
        assertThat(login.headers().firstValue("Location").orElse("")).endsWith("/");
    }

    private String tokenCsrfDe(String ruta) throws Exception {
        return tokenCsrfDe(cliente, ruta);
    }

    private String tokenCsrfDe(HttpClient cliente, String ruta) throws Exception {
        HttpResponse<String> pagina = get(cliente, ruta);
        Matcher matcher = CSRF.matcher(pagina.body());
        assertThat(matcher.find()).as("token CSRF en %s", ruta).isTrue();
        return matcher.group(1);
    }

    private static String codificar(String valor) {
        return URLEncoder.encode(valor, StandardCharsets.UTF_8);
    }

    /** Formulario renderizado: método, acción y el HTML interior donde viven sus controles. */
    private record Formulario(String metodo, String accion, String interior) {
        boolean post() {
            return "post".equalsIgnoreCase(metodo);
        }
    }
}

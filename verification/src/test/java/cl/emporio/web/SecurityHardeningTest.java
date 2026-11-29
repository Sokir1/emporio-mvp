package cl.emporio.web;

import cl.emporio.controller.Forms;
import cl.emporio.model.AppUser;
import cl.emporio.model.Location;
import cl.emporio.model.Lot;
import cl.emporio.repository.LotRepository;
import cl.emporio.repository.LocationRepository;
import cl.emporio.repository.MovementRepository;
import cl.emporio.repository.ProductRepository;
import cl.emporio.repository.SaleLineRepository;
import cl.emporio.repository.SaleRepository;
import cl.emporio.repository.SupplierRepository;
import cl.emporio.repository.UserRepository;
import cl.emporio.security.LoginAttemptService;
import cl.emporio.service.BusinessClock;
import cl.emporio.service.InventoryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Suite de regresión del endurecimiento de seguridad (OWASP Top 10) de Emporio.
 *
 * <p>A diferencia de {@link SecurityTest}, que usa MockMvc, esta clase levanta el servidor
 * embebido en un puerto aleatorio y habla HTTP real. Es necesario para comprobar lo que solo
 * existe en el contenedor: los atributos {@code HttpOnly} y {@code SameSite} de la cookie de
 * sesión, la rotación del identificador de sesión al autenticarse y las cabeceras que
 * acompañan a cada respuesta.</p>
 *
 * <p>Cubre, en términos de OWASP:</p>
 * <ul>
 *   <li>A03 (inyección): XSS almacenado en el nombre/descripción de un producto y en el
 *       motivo de un movimiento; Thymeleaf debe escapar el HTML al renderizar.</li>
 *   <li>A01 (control de acceso roto): VENTAS no puede leer ni ejecutar rutas ADMIN, y los
 *       POST mutantes exigen token CSRF válido.</li>
 *   <li>A05 (configuración incorrecta): CSP, {@code X-Content-Type-Options},
 *       {@code X-Frame-Options}, {@code Referrer-Policy} y {@code Permissions-Policy}.</li>
 *   <li>A07 (fallos de identificación): rotación del id de sesión (fijación) y bloqueo
 *       temporal de la cuenta tras intentos fallidos repetidos.</li>
 * </ul>
 *
 * <p>La clase es autocontenida: crea sus propias cuentas y datos con el prefijo
 * {@code hard.} y los limpia antes de cada prueba, sin tocar las pruebas existentes.</p>
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    // Umbral bajo y local a esta clase para provocar el bloqueo en pocos intentos.
    // El perfil test eleva el máximo a 1000 justamente para no bloquear al resto de la suite.
    properties = {
        "emporio.security.login.max-intentos=3",
        "emporio.security.login.ventana=PT10M",
        "emporio.security.login.bloqueo=PT10M"
    })
@ActiveProfiles("test")
@DisplayName("Endurecimiento de seguridad OWASP")
class SecurityHardeningTest {

    private static final String CLAVE = "Clave-Hardening-123";
    private static final String PAYLOAD = "<script>alert(1)</script>";
    private static final String PAYLOAD_ESCAPADO = "&lt;script&gt;alert(1)&lt;/script&gt;";
    private static final String IMAGEN = "<img src=x onerror=alert(1)>";
    private static final String IMAGEN_ESCAPADA = "&lt;img src=x onerror=alert(1)&gt;";
    private static final Pattern CAMPO_CSRF =
        Pattern.compile("<input[^>]*name=\"_csrf\"[^>]*value=\"([^\"]+)\"");

    @LocalServerPort
    private int puerto;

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
    @Autowired private LoginAttemptService intentosLogin;
    @Autowired private PasswordEncoder passwords;
    @Autowired private PlatformTransactionManager transactions;

    @BeforeEach
    void limpiarDatosDePrueba() {
        users.findAll().stream()
            .filter(usuario -> usuario.username.startsWith("hard."))
            .forEach(users::delete);
        new TransactionTemplate(transactions).executeWithoutResult(estado -> {
            movements.deleteAllInBatch();
            saleLines.deleteAllInBatch();
            sales.deleteAllInBatch();
            lots.deleteAllInBatch();
            products.deleteAllInBatch();
            locations.deleteAllInBatch();
            suppliers.deleteAllInBatch();
        });
    }

    // ---------------------------------------------------------------------------------
    // A03: XSS almacenado
    // ---------------------------------------------------------------------------------

    @Test
    @DisplayName("El XSS almacenado en un producto y en el motivo de un movimiento se escapa al renderizar")
    void xssAlmacenadoSeEscapa() throws Exception {
        Navegador admin = sesionAdmin("hard.xss");
        String token = tokenCsrf(admin, "/productos/nuevo");

        Respuesta creado = admin.post("/productos/nuevo", productoForm("XSS-01", PAYLOAD, IMAGEN), token);
        assertThat(creado.estado()).as("Crear el producto con el payload debe redirigir").isEqualTo(302);
        long productoId = idDeProducto(creado.cabecera("Location"));
        String rutaProducto = "/productos/" + productoId;

        Respuesta detalle = admin.get(rutaProducto);
        assertThat(detalle.estado()).isEqualTo(200);
        afirmarScriptEscapado(detalle.cuerpo());
        assertThat(detalle.cuerpo())
            .as("La descripción con una etiqueta HTML también debe escaparse")
            .doesNotContain(IMAGEN)
            .contains(IMAGEN_ESCAPADA);

        Respuesta listado = admin.get("/productos");
        assertThat(listado.estado()).isEqualTo(200);
        afirmarScriptEscapado(listado.cuerpo());

        Location bodega = ubicacion("Bodega XSS");
        Respuesta entrada = admin.post("/entradas/nueva", Map.of(
            "productId", Long.toString(productoId),
            "locationId", Long.toString(bodega.id),
            "code", "LOTE-XSS-1",
            "quantity", "10",
            "unitCost", "500",
            "receivedOn", clock.today().toString(),
            "expiresOn", clock.today().plusDays(30).toString(),
            "quality", "APTO",
            "reason", PAYLOAD), token);
        assertThat(entrada.estado()).as("La recepción con el payload debe registrarse").isEqualTo(302);

        Lot lote = lots.findByProductIdOrderByIdAsc(productoId).get(0);
        Respuesta ajuste = admin.post("/bodega/ajustar", Map.of(
            "lotId", Long.toString(lote.id),
            "counted", "8",
            "reason", PAYLOAD), token);
        assertThat(ajuste.estado()).as("El ajuste con el payload debe registrarse").isEqualTo(302);

        Respuesta movimientos = admin.get("/movimientos");
        assertThat(movimientos.estado()).isEqualTo(200);
        assertThat(movimientos.cuerpo())
            .as("El motivo del movimiento tiene que aparecer en el historial")
            .contains("LOTE-XSS-1");
        afirmarScriptEscapado(movimientos.cuerpo());

        afirmarScriptEscapado(admin.get(rutaProducto).cuerpo());
    }

    // ---------------------------------------------------------------------------------
    // A01: CSRF en rutas mutantes
    // ---------------------------------------------------------------------------------

    @Test
    @DisplayName("Un POST mutante sin token CSRF se rechaza con 403 y no persiste datos")
    void postSinTokenCsrfDevuelve403() throws Exception {
        Navegador admin = sesionAdmin("hard.csrf");
        // Deja un token válido en la cookie: así el rechazo es por el token ausente
        // en la petición y no porque el cliente nunca haya recibido uno.
        tokenCsrf(admin, "/productos/nuevo");

        Respuesta producto = admin.postSinToken("/productos/nuevo",
            productoForm("CSRF-01", "Producto CSRF", ""));
        assertThat(producto.estado()).as("POST /productos/nuevo sin token").isEqualTo(403);
        assertThat(producto.cuerpo()).contains("No tienes permiso");
        assertThat(products.findBySkuIgnoreCase("CSRF-01")).isEmpty();

        Respuesta usuario = admin.postSinToken("/usuarios", Map.of(
            "username", "csrf.invalido",
            "displayName", "CSRF",
            "password", CLAVE,
            "role", "VENTAS"));
        assertThat(usuario.estado()).as("POST /usuarios sin token").isEqualTo(403);
        assertThat(users.findByUsernameIgnoreCase("csrf.invalido")).isEmpty();

        Respuesta ajuste = admin.postSinToken("/bodega/ajustar",
            Map.of("lotId", "1", "counted", "1", "reason", "csrf"));
        assertThat(ajuste.estado()).as("POST /bodega/ajustar sin token").isEqualTo(403);

        Respuesta venta = admin.postSinToken("/ventas/nueva", Map.of("locationId", "1"));
        assertThat(venta.estado()).as("POST /ventas/nueva sin token").isEqualTo(403);

        // Control positivo: la misma petición con el token de la página sí se procesa.
        Respuesta valida = admin.post("/productos/nuevo",
            productoForm("CSRF-02", "Producto CSRF válido", ""), tokenCsrf(admin, "/productos/nuevo"));
        assertThat(valida.estado()).isEqualTo(302);
        assertThat(products.findBySkuIgnoreCase("CSRF-02")).isPresent();
    }

    @Test
    @DisplayName("Un POST mutante con un token CSRF que no corresponde se rechaza con 403")
    void tokenCsrfInvalidoDevuelve403() throws Exception {
        Navegador admin = sesionAdmin("hard.csrf2");
        // Hay un token válido en la cookie; el header enviado no coincide con él.
        tokenCsrf(admin, "/productos/nuevo");

        Respuesta r = admin.post("/productos/nuevo",
            productoForm("CSRF-03", "Producto CSRF falsificado", ""), "token-que-no-corresponde");
        assertThat(r.estado()).isEqualTo(403);
        assertThat(products.findBySkuIgnoreCase("CSRF-03")).isEmpty();
    }

    // ---------------------------------------------------------------------------------
    // A05: cabeceras de seguridad y cookie de sesión
    // ---------------------------------------------------------------------------------

    @Test
    @DisplayName("El login y las páginas privadas envían las cabeceras de seguridad esperadas")
    void cabecerasDeSeguridadEnLoginYPaginasPrivadas() throws Exception {
        Navegador nav = new Navegador();
        Respuesta login = nav.get("/login");
        assertThat(login.estado()).isEqualTo(200);
        afirmarCabecerasDeSeguridad(login);

        usuario("hard.headers", CLAVE, "ADMIN");
        Respuesta autenticado = iniciarSesion(nav, "hard.headers", CLAVE);
        assertThat(autenticado.estado()).isEqualTo(302);

        Respuesta privada = nav.get("/productos");
        assertThat(privada.estado()).isEqualTo(200);
        afirmarCabecerasDeSeguridad(privada);
        assertThat(privada.cabecera("Cache-Control"))
            .as("Las páginas privadas no deben cachearse")
            .contains("no-store");
    }

    @Test
    @DisplayName("La cookie de sesión emitida al ingresar es HttpOnly y SameSite=Lax")
    void cookieDeSesionHttpOnlyYSameSite() throws Exception {
        usuario("hard.cookie", CLAVE, "ADMIN");
        Navegador nav = new Navegador();

        Respuesta login = iniciarSesion(nav, "hard.cookie", CLAVE);
        assertThat(login.estado()).isEqualTo(302);

        String setCookie = nav.setCookie("JSESSIONID");
        assertThat(setCookie).as("El login debe emitir la cookie JSESSIONID").isNotBlank();
        assertThat(setCookie.toLowerCase(Locale.ROOT))
            .as("JSESSIONID debe ser HttpOnly y SameSite=Lax, pero fue: %s", setCookie)
            .contains("httponly")
            .contains("samesite=lax");

        Respuesta formulario = nav.get("/productos/nuevo");
        assertThat(formulario.estado()).isEqualTo(200);
        assertThat(nav.cookie("XSRF-TOKEN"))
            .as("La cookie del token CSRF debe existir tras abrir un formulario")
            .isNotBlank();
        assertThat(nav.setCookie("XSRF-TOKEN"))
            .as("La cookie del token CSRF también debe ser SameSite=Lax; cabeceras vistas: %s", nav.setCookies())
            .contains("SameSite=Lax");
    }

    // ---------------------------------------------------------------------------------
    // A07: fijación de sesión y bloqueo por intentos fallidos
    // ---------------------------------------------------------------------------------

    @Test
    @DisplayName("El identificador de sesión cambia al autenticarse y el anterior queda inútil")
    void elIdDeSesionCambiaAlIngresar() throws Exception {
        usuario("hard.fixation", CLAVE, "ADMIN");
        Navegador nav = new Navegador();

        Respuesta protegida = nav.get("/productos");
        assertThat(protegida.estado()).isEqualTo(302);
        String idAntes = nav.cookie("JSESSIONID");
        assertThat(idAntes)
            .as("La visita anónima a una ruta privada debe crear una sesión")
            .isNotBlank();

        Respuesta login = iniciarSesion(nav, "hard.fixation", CLAVE);
        assertThat(login.estado()).isEqualTo(302);
        assertThat(ruta(login.cabecera("Location"))).isEqualTo("/");

        String idDespues = nav.cookie("JSESSIONID");
        assertThat(idDespues).isNotBlank().isNotEqualTo(idAntes);

        Navegador conSesionAnterior = new Navegador();
        conSesionAnterior.fijarCookie("JSESSIONID", idAntes);
        Respuesta reutilizada = conSesionAnterior.get("/productos");
        assertThat(reutilizada.estado())
            .as("El id de sesión previo al login no debe seguir autenticando")
            .isEqualTo(302);
        assertThat(ruta(reutilizada.cabecera("Location"))).contains("/login");

        assertThat(nav.get("/productos").estado()).as("La sesión nueva sí está autenticada").isEqualTo(200);
    }

    @Test
    @DisplayName("Los intentos fallidos repetidos bloquean la cuenta aunque luego se use la clave correcta")
    void intentosFallidosRepetidosBloqueanLaCuenta() throws Exception {
        usuario("hard.lock", CLAVE, "VENTAS");
        // Un reintento manual en el mismo contexto no debe arrastrar un bloqueo anterior.
        intentosLogin.exito("hard.lock", "127.0.0.1");
        Navegador nav = new Navegador();

        for (int intento = 1; intento <= 3; intento++) {
            Respuesta fallo = iniciarSesion(nav, "hard.lock", "clave-equivocada-" + intento);
            assertThat(fallo.estado()).isEqualTo(302);
            if (intento < 3) {
                assertThat(ruta(fallo.cabecera("Location"))).isEqualTo("/login?error");
            } else {
                assertThat(ruta(fallo.cabecera("Location")))
                    .as("Al tercer fallo la cuenta debe quedar bloqueada")
                    .startsWith("/login/bloqueado");
            }
        }

        Respuesta bloqueada = iniciarSesion(nav, "hard.lock", CLAVE);
        assertThat(bloqueada.estado()).isEqualTo(302);
        assertThat(ruta(bloqueada.cabecera("Location")))
            .as("Con la cuenta bloqueada ni la clave correcta debe autenticar")
            .startsWith("/login/bloqueado");

        Respuesta paginaBloqueo = nav.get("/login/bloqueado?minutos=10");
        assertThat(paginaBloqueo.estado()).isEqualTo(200);
        assertThat(paginaBloqueo.cuerpo()).contains("Demasiados intentos fallidos");

        assertThat(nav.get("/productos").estado()).as("No debe haber sesión autenticada").isEqualTo(302);
    }

    // ---------------------------------------------------------------------------------
    // A01: escalada de roles
    // ---------------------------------------------------------------------------------

    @Test
    @DisplayName("VENTAS no puede leer ni ejecutar rutas de ADMIN")
    void ventasNoEscalaAPermisosDeAdministracion() throws Exception {
        usuario("hard.ventas", CLAVE, "VENTAS");
        Navegador nav = new Navegador();
        Respuesta login = iniciarSesion(nav, "hard.ventas", CLAVE);
        assertThat(login.estado()).isEqualTo(302);

        assertThat(nav.get("/ventas").estado())
            .as("VENTAS conserva las rutas de su rol")
            .isEqualTo(200);

        for (String ruta : List.of("/usuarios", "/productos/nuevo", "/entradas/nueva",
            "/reportes/inventario.csv")) {
            Respuesta denegada = nav.get(ruta);
            assertThat(denegada.estado()).as("VENTAS debe recibir 403 en %s", ruta).isEqualTo(403);
            assertThat(denegada.cuerpo()).contains("No tienes permiso");
        }

        Respuesta usuario = nav.post("/usuarios", Map.of(
            "username", "escalada.ventas",
            "displayName", "Escalada",
            "password", CLAVE,
            "role", "ADMIN"), tokenCsrf(nav, "/ventas/nueva"));
        assertThat(usuario.estado()).as("VENTAS no puede crear usuarios").isEqualTo(403);
        assertThat(users.findByUsernameIgnoreCase("escalada.ventas")).isEmpty();

        Respuesta producto = nav.post("/productos/nuevo",
            productoForm("ESC-01", "Escalada", ""), tokenCsrf(nav, "/ventas/nueva"));
        assertThat(producto.estado()).as("VENTAS no puede crear productos").isEqualTo(403);
        assertThat(products.findBySkuIgnoreCase("ESC-01")).isEmpty();
    }

    // ---------------------------------------------------------------------------------
    // Utilidades de datos
    // ---------------------------------------------------------------------------------

    private AppUser usuario(String nombre, String clave, String rol) {
        users.findByUsernameIgnoreCase(nombre).ifPresent(users::delete);
        AppUser usuario = new AppUser();
        usuario.username = nombre;
        usuario.displayName = "Usuario " + nombre;
        usuario.role = rol;
        usuario.enabled = true;
        usuario.passwordHash = passwords.encode(clave);
        return users.save(usuario);
    }

    private Location ubicacion(String nombre) {
        Forms.LocationForm form = new Forms.LocationForm();
        form.name = nombre;
        form.description = "Lugar de prueba de endurecimiento";
        return inventory.saveLocation(null, form);
    }

    private static Map<String, String> productoForm(String sku, String nombre, String descripcion) {
        Map<String, String> campos = new LinkedHashMap<>();
        campos.put("sku", sku);
        campos.put("name", nombre);
        campos.put("category", "Frutos secos");
        campos.put("unit", "kg");
        campos.put("minimumStock", "0");
        campos.put("salePrice", "1000");
        campos.put("description", descripcion);
        return campos;
    }

    // ---------------------------------------------------------------------------------
    // Utilidades de navegación HTTP real
    // ---------------------------------------------------------------------------------

    private Navegador sesionAdmin(String nombre) throws Exception {
        usuario(nombre, CLAVE, "ADMIN");
        Navegador nav = new Navegador();
        Respuesta login = iniciarSesion(nav, nombre, CLAVE);
        assertThat(login.estado()).as("El administrador de prueba debe poder entrar").isEqualTo(302);
        assertThat(ruta(login.cabecera("Location"))).isEqualTo("/");
        return nav;
    }

    /** Envía el formulario de login con el token CSRF que publica la propia página. */
    private Respuesta iniciarSesion(Navegador nav, String usuario, String clave) throws Exception {
        Respuesta pagina = nav.get("/login");
        assertThat(pagina.estado()).as("GET /login debe responder 200").isEqualTo(200);
        return nav.postFormulario("/login", Map.of(
            "username", usuario,
            "password", clave,
            "_csrf", campoCsrf(pagina.cuerpo())));
    }

    /** Token CSRF vigente, leído del formulario real de una página accesible al usuario. */
    private String tokenCsrf(Navegador nav, String rutaConFormulario) throws Exception {
        Respuesta pagina = nav.get(rutaConFormulario);
        assertThat(pagina.estado())
            .as("La página %s debe abrirse para obtener el token CSRF", rutaConFormulario)
            .isEqualTo(200);
        return campoCsrf(pagina.cuerpo());
    }

    private static String campoCsrf(String html) {
        Matcher matcher = CAMPO_CSRF.matcher(html);
        assertThat(matcher.find())
            .as("La página debe incluir el campo oculto _csrf")
            .isTrue();
        return matcher.group(1);
    }

    /** Normaliza un {@code Location} absoluto o relativo a solo ruta + query, sin el origen. */
    private static String ruta(String location) {
        assertThat(location).as("La respuesta debe incluir cabecera Location").isNotBlank();
        String absoluta = location.startsWith("http://") || location.startsWith("https://")
            ? location
            : "http://localhost" + (location.startsWith("/") ? "" : "/") + location;
        URI uri = URI.create(absoluta);
        return uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
    }

    private static long idDeProducto(String location) {
        Matcher matcher = Pattern.compile("/productos/(\\d+)").matcher(location == null ? "" : location);
        assertThat(matcher.find())
            .as("La redirección debe apuntar al producto creado: %s", location)
            .isTrue();
        return Long.parseLong(matcher.group(1));
    }

    private static void afirmarScriptEscapado(String html) {
        assertThat(html)
            .as("El HTML no debe contener el script almacenado sin escapar")
            .doesNotContain(PAYLOAD)
            .contains(PAYLOAD_ESCAPADO);
    }

    private static void afirmarCabecerasDeSeguridad(Respuesta respuesta) {
        String csp = respuesta.cabecera("Content-Security-Policy");
        assertThat(csp)
            .as("La CSP debe bloquear recursos externos, objetos e iframes ajenos")
            .contains("default-src 'self'")
            .contains("object-src 'none'")
            .contains("base-uri 'self'")
            .contains("frame-ancestors 'self'");
        assertThat(respuesta.cabecera("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(respuesta.cabecera("X-Frame-Options")).isEqualTo("SAMEORIGIN");
        assertThat(respuesta.cabecera("Referrer-Policy")).isEqualTo("no-referrer");
        assertThat(respuesta.cabecera("Permissions-Policy"))
            .contains("camera=()")
            .contains("geolocation=()");
    }

    private String base() {
        return "http://127.0.0.1:" + puerto;
    }

    private static String formulario(Map<String, String> campos) {
        return campos.entrySet().stream()
            .map(campo -> URLEncoder.encode(campo.getKey(), StandardCharsets.UTF_8) + "="
                + URLEncoder.encode(campo.getValue(), StandardCharsets.UTF_8))
            .collect(Collectors.joining("&"));
    }

    /** Respuesta HTTP con estado, cabeceras y cuerpo ya decodificado como UTF-8. */
    private record Respuesta(int estado, HttpHeaders cabeceras, String cuerpo) {
        String cabecera(String nombre) {
            return String.join(" ", cabeceras.allValues(nombre));
        }
    }

    /**
     * Cliente HTTP de prueba: guarda las cookies que emite el servidor (incluido el
     * {@code Set-Cookie} crudo, para inspeccionar HttpOnly/SameSite) y no sigue redirecciones,
     * de modo que cada prueba pueda comprobar el destino exacto.
     */
    private final class Navegador {

        private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
        private final Map<String, String> cookies = new LinkedHashMap<>();
        private final Map<String, String> setCookies = new LinkedHashMap<>();

        Respuesta get(String ruta) throws Exception {
            return enviar("GET", ruta, null, null);
        }

        /** POST con un token explícito. */
        Respuesta post(String ruta, Map<String, String> campos, String token) throws Exception {
            return enviar("POST", ruta, campos, token);
        }

        /** POST sin token: ni cabecera ni parámetro, aunque la cookie CSRF viaje igual. */
        Respuesta postSinToken(String ruta, Map<String, String> campos) throws Exception {
            return enviar("POST", ruta, campos, null);
        }

        /** POST como un formulario del navegador: el token viaja en el cuerpo como {@code _csrf}. */
        Respuesta postFormulario(String ruta, Map<String, String> campos) throws Exception {
            return enviar("POST", ruta, campos, null);
        }

        String cookie(String nombre) {
            return cookies.get(nombre);
        }

        String setCookie(String nombre) {
            return setCookies.get(nombre);
        }

        Map<String, String> setCookies() {
            return Map.copyOf(setCookies);
        }

        void fijarCookie(String nombre, String valor) {
            cookies.put(nombre, valor);
        }

        private Respuesta enviar(String metodo, String ruta, Map<String, String> campos, String token)
                throws Exception {
            HttpRequest.Builder peticion = HttpRequest.newBuilder(URI.create(base() + ruta))
                .timeout(Duration.ofSeconds(10))
                .header("Accept", "text/html,application/xhtml+xml;q=0.9,*/*;q=0.8");
            if (!cookies.isEmpty()) {
                peticion.header("Cookie", cookies.entrySet().stream()
                    .map(cookie -> cookie.getKey() + "=" + cookie.getValue())
                    .collect(Collectors.joining("; ")));
            }
            if ("POST".equals(metodo)) {
                peticion.header("Content-Type", "application/x-www-form-urlencoded");
                if (token != null) peticion.header("X-XSRF-TOKEN", token);
                peticion.POST(HttpRequest.BodyPublishers.ofString(formulario(campos)));
            } else {
                peticion.GET();
            }
            HttpResponse<String> respuesta = http.send(peticion.build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            guardarCookies(respuesta);
            return new Respuesta(respuesta.statusCode(), respuesta.headers(), respuesta.body());
        }

        private void guardarCookies(HttpResponse<?> respuesta) {
            for (String setCookie : respuesta.headers().allValues("set-cookie")) {
                String par = setCookie.split(";", 2)[0];
                int igual = par.indexOf('=');
                if (igual <= 0) {
                    continue;
                }
                String nombre = par.substring(0, igual).trim();
                String valor = par.substring(igual + 1).trim();
                boolean expirada = valor.isEmpty()
                    || setCookie.toLowerCase(Locale.ROOT).contains("max-age=0");
                if (expirada) {
                    cookies.remove(nombre);
                    setCookies.remove(nombre);
                } else {
                    cookies.put(nombre, valor);
                    setCookies.put(nombre, setCookie);
                }
            }
        }
    }
}

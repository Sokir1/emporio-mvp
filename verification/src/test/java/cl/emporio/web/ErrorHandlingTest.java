package cl.emporio.web;

import cl.emporio.model.AppUser;
import cl.emporio.model.Product;
import cl.emporio.repository.LotRepository;
import cl.emporio.repository.LocationRepository;
import cl.emporio.repository.MovementRepository;
import cl.emporio.repository.ProductRepository;
import cl.emporio.repository.SaleLineRepository;
import cl.emporio.repository.SaleRepository;
import cl.emporio.repository.SupplierRepository;
import cl.emporio.repository.UserRepository;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pruebas de errores sobre el servidor real (Tomcat en puerto aleatorio): así se ejerce el
 * despacho de errores de Spring Boot, que MockMvc no reproduce. Se verifica que el 404 use
 * la plantilla de error, que el mensaje sea amable y que no se filtren detalles internos.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DisplayName("Manejo de errores HTTP")
class ErrorHandlingTest {

    private static final String USUARIO = "errores-admin";
    private static final String CLAVE = "Clave-Errores-123";
    private static final String SKU_EXISTENTE = "DUP-01";
    private static final Pattern CSRF = Pattern.compile("name=\"_csrf\"[^>]*value=\"([^\"]+)\"");

    @LocalServerPort private int puerto;
    @Autowired private UserRepository users;
    @Autowired private ProductRepository products;
    @Autowired private LotRepository lots;
    @Autowired private LocationRepository locations;
    @Autowired private SupplierRepository suppliers;
    @Autowired private SaleRepository sales;
    @Autowired private SaleLineRepository saleLines;
    @Autowired private MovementRepository movements;
    @Autowired private PasswordEncoder passwords;
    @Autowired private PlatformTransactionManager transactions;

    private HttpClient cliente;

    @BeforeEach
    void preparar() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            movements.deleteAllInBatch();
            saleLines.deleteAllInBatch();
            sales.deleteAllInBatch();
            lots.deleteAllInBatch();
            products.deleteAllInBatch();
            locations.deleteAllInBatch();
            suppliers.deleteAllInBatch();
        });
        users.findByUsernameIgnoreCase(USUARIO).ifPresent(users::delete);
        AppUser user = new AppUser();
        user.username = USUARIO;
        user.displayName = "Cuenta de errores";
        user.role = "ADMIN";
        user.enabled = true;
        user.passwordHash = passwords.encode(CLAVE);
        users.save(user);

        Product existente = new Product();
        existente.sku = SKU_EXISTENTE;
        existente.name = "Producto ya registrado";
        existente.category = "Frutos secos";
        existente.unit = "kg";
        existente.minimumStock = BigDecimal.ZERO;
        existente.salePrice = new BigDecimal("1000");
        existente.description = "";
        products.save(existente);

        cliente = HttpClient.newBuilder()
            .cookieHandler(new CookieManager())
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    }

    @Test
    @DisplayName("Una ruta inexistente devuelve 404 con la plantilla de error y sin trazas")
    void rutaInexistente() throws Exception {
        iniciarSesion();

        HttpResponse<String> respuesta = get("/ruta-que-no-existe");

        assertThat(respuesta.statusCode()).isEqualTo(404);
        assertThat(respuesta.headers().firstValue("Content-Type").orElse(""))
            .startsWith("text/html");
        assertThat(respuesta.body())
            .contains("No pudimos completar la acción.")
            .contains("id=\"go-back\"")
            .contains("Ir al resumen")
            .doesNotContain("java.lang.", "org.springframework", "org.hibernate",
                "at cl.emporio", "StackTrace", "SQLException");
    }

    @Test
    @DisplayName("Un id de producto inexistente devuelve 404 con un mensaje amable, no un stack trace")
    void productoInexistente() throws Exception {
        iniciarSesion();

        HttpResponse<String> respuesta = get("/productos/9999");

        assertThat(respuesta.statusCode()).isEqualTo(404);
        assertThat(respuesta.body())
            .contains("Vuelve a intentarlo o revisa que la dirección sea correcta.")
            .contains("class=\"card error-card\"")
            .doesNotContain("java.lang.", "at cl.emporio", "StackTrace", "SQLException");
    }

    @Test
    @DisplayName("WebAdvice muestra el mensaje de negocio sin filtrar detalles internos")
    void errorDeNegocioSinDetallesInternos() throws Exception {
        iniciarSesion();
        String token = tokenCsrfDe("/productos/nuevo");

        HttpResponse<String> respuesta = post("/productos/nuevo", "sku=" + SKU_EXISTENTE
            + "&name=Duplicado&category=Frutos+secos&unit=kg&minimumStock=0&salePrice=1000"
            + "&_csrf=" + codificar(token));

        assertThat(respuesta.statusCode()).isEqualTo(422);
        assertThat(respuesta.body())
            .contains("Ese código ya está registrado.")
            .contains("class=\"card error-card\"")
            .doesNotContain("java.lang.", "org.hibernate", "SQLException",
                "at cl.emporio", "StackTrace", "DataIntegrityViolationException");
    }

    @Test
    @DisplayName("Un parámetro con tipo inválido devuelve 400 con la plantilla de error")
    void parametroConTipoInvalido() throws Exception {
        iniciarSesion();

        HttpResponse<String> respuesta = get("/productos/no-es-un-numero");

        assertThat(respuesta.statusCode()).isEqualTo(400);
        assertThat(respuesta.body())
            .contains("No pudimos completar la acción.")
            .doesNotContain("java.lang.", "MethodArgumentTypeMismatchException", "at cl.emporio");
    }

    private String base() {
        return "http://127.0.0.1:" + puerto;
    }

    private HttpResponse<String> get(String ruta) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(base() + ruta))
            .header("Accept", "text/html,application/xhtml+xml")
            .GET()
            .build();
        return cliente.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> post(String ruta, String cuerpo) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(base() + ruta))
            .header("Accept", "text/html,application/xhtml+xml")
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(cuerpo, StandardCharsets.UTF_8))
            .build();
        return cliente.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private void iniciarSesion() throws Exception {
        String token = tokenCsrfDe("/login");
        HttpResponse<String> login = post("/login",
            "username=" + codificar(USUARIO) + "&password=" + codificar(CLAVE) + "&_csrf=" + codificar(token));
        assertThat(login.statusCode()).isEqualTo(302);
        assertThat(login.headers().firstValue("Location").orElse("")).endsWith("/");
    }

    private String tokenCsrfDe(String ruta) throws Exception {
        HttpResponse<String> pagina = get(ruta);
        Matcher matcher = CSRF.matcher(pagina.body());
        assertThat(matcher.find()).as("token CSRF en %s", ruta).isTrue();
        return matcher.group(1);
    }

    private static String codificar(String valor) {
        return URLEncoder.encode(valor, StandardCharsets.UTF_8);
    }
}

package cl.emporio.api;

import cl.emporio.model.Lot;
import cl.emporio.model.Movement;
import cl.emporio.model.Product;
import cl.emporio.model.Sale;
import cl.emporio.repository.LocationRepository;
import cl.emporio.repository.LotRepository;
import cl.emporio.repository.ProductRepository;
import cl.emporio.service.BusinessClock;
import cl.emporio.service.InventoryQueries;
import cl.emporio.service.InventoryService;
import cl.emporio.service.command.SaleLineInput;
import cl.emporio.service.command.SellCommand;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * API REST versionada del Emporio ({@code /api/v1}).
 *
 * <p>Es una fachada JSON sobre los mismos servicios de inventario que usan las pantallas
 * MVC: no duplica reglas de negocio ni escribe stock por su cuenta. La autorización se
 * define en {@code SecurityConfig} y los errores se traducen a RFC 7807 en
 * {@link ApiExceptionHandler}.</p>
 *
 * <p>Convenciones:</p>
 * <ul>
 *   <li>lectura y creación de ventas: cualquier usuario autenticado;</li>
 *   <li>{@code GET /reconciliation}: solo ADMIN;</li>
 *   <li>las escrituras requieren el token CSRF de la sesión. {@code GET /csrf} entrega el
 *       valor y la cabecera a usar ({@code X-XSRF-TOKEN}); el mismo token viaja en la
 *       cookie {@code XSRF-TOKEN}, igual que en las pantallas.</li>
 * </ul>
 */
@Tag(name = "Inventario", description = "Productos, existencias, alertas, ventas, movimientos y auditoría")
@RestController
@RequestMapping("/api/v1")
public class ApiInventoryController {

    private final InventoryQueries queries;
    private final InventoryService inventory;
    private final ProductRepository products;
    private final LotRepository lots;
    private final LocationRepository locations;
    private final ApiReconciliationService reconciliation;
    private final BusinessClock clock;
    private final IdempotenciaVentas idempotencia;

    public ApiInventoryController(InventoryQueries queries, InventoryService inventory,
                                  ProductRepository products, LotRepository lots,
                                  LocationRepository locations,
                                  ApiReconciliationService reconciliation, BusinessClock clock,
                                  IdempotenciaVentas idempotencia) {
        this.queries = queries;
        this.inventory = inventory;
        this.products = products;
        this.lots = lots;
        this.locations = locations;
        this.reconciliation = reconciliation;
        this.clock = clock;
        this.idempotencia = idempotencia;
    }

    @Operation(summary = "Lista el catálogo con existencias físicas y disponibles",
        description = """
            El parámetro opcional `locationId` acota los totales de stock a esa ubicación
            (físico, disponible, retenido, vencido, estado, ubicaciones y próximo
            vencimiento). Sin el parámetro la respuesta conserva el contrato histórico con
            los totales de todas las ubicaciones. Una ubicación inexistente devuelve 404.
            """)
    @GetMapping("/products")
    public ApiDtos.ProductPage products(
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int size,
        @RequestParam(defaultValue = "") String search,
        @RequestParam(defaultValue = "") String category,
        @RequestParam(defaultValue = "") String status,
        @Parameter(description = "Si se indica, los totales de stock se calculan solo con esa ubicación.")
        @RequestParam(required = false) Long locationId) {
        if (locationId != null && !locations.existsById(locationId)) {
            throw new ApiExceptionHandler.RecursoNoEncontradoException("Ubicación no encontrada.");
        }
        InventoryQueries.Pagina<InventoryQueries.StockRow> pagina =
            queries.productos(page, size, search, category, status, null, locationId);
        List<ApiDtos.ProductSummary> items = pagina.items().stream()
            .map(ApiInventoryController::resumen)
            .toList();
        return new ApiDtos.ProductPage(items, pagina.page(), pagina.size(), pagina.total(), pagina.totalPages());
    }

    @Operation(summary = "Detalle de un producto con sus lotes")
    @GetMapping("/products/{id}")
    public ApiDtos.ProductDetail product(@PathVariable Long id, Authentication autenticacion) {
        Product producto = products.findById(id)
            .orElseThrow(() -> new ApiExceptionHandler.RecursoNoEncontradoException("Producto no encontrado."));
        List<Lot> lotes = lots.findByProductIdOrderByIdAsc(id);
        // El costo unitario es información de compra: solo ADMIN la recibe.
        boolean admin = esAdmin(autenticacion);
        return new ApiDtos.ProductDetail(resumen(producto, lotes),
            lotes.stream().map(lote -> detalle(lote, admin)).toList());
    }

    @Operation(summary = "Alertas de stock bajo y de vencimiento próximo (14 días)")
    @GetMapping("/alerts")
    public ApiDtos.Alerts alerts() {
        LocalDate hoy = clock.today();
        InventoryQueries.Dashboard tablero = queries.dashboard();
        List<ApiDtos.StockAlert> stockBajo = tablero.low().stream()
            .map(ApiInventoryController::alerta)
            .toList();
        List<ApiDtos.ExpiryAlert> porVencer = tablero.expiring().stream()
            .map(lote -> vencimiento(lote, hoy))
            .toList();
        return new ApiDtos.Alerts(hoy, stockBajo, porVencer);
    }

    @Operation(summary = "Ventas recientes, de la más nueva a la más antigua")
    @GetMapping("/sales")
    public ApiDtos.SalePage sales(
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int size) {
        InventoryQueries.Pagina<Sale> pagina = queries.ventas(page, size);
        return new ApiDtos.SalePage(pagina.items().stream().map(ApiInventoryController::venta).toList(),
            pagina.page(), pagina.size(), pagina.total(), pagina.totalPages());
    }

    @Operation(summary = "Registra una venta y descuenta stock por FEFO",
        description = """
            Acepta la cabecera opcional `Idempotency-Key` (UUID u opaca). Si la clave ya se
            usó en una venta exitosa del mismo usuario, devuelve la misma respuesta guardada
            (estado y cuerpo) sin registrar otra venta ni descontar stock de nuevo. Sin la
            cabecera el comportamiento es el histórico.

            El registro vive en la memoria del proceso (TTL de 24 h y tope de 10.000
            entradas por defecto): se pierde al reiniciar y no se comparte entre instancias.
            """)
    @ApiResponses(@ApiResponse(responseCode = "201",
        description = "Venta registrada o respuesta idempotente reutilizada"))
    @PostMapping("/sales")
    // Documenta el 201 en OpenAPI; el estado real lo lleva el ResponseEntity, porque un
    // reintento reutiliza la respuesta guardada con su mismo estado.
    @ResponseStatus(HttpStatus.CREATED)
    public ResponseEntity<ApiDtos.SaleSummary> sale(
            @Parameter(name = "Idempotency-Key", required = false,
                description = "Clave opaca para reintentos seguros; se recomienda un UUID.")
            @RequestHeader(name = "Idempotency-Key", required = false) String claveIdempotencia,
            @Valid @RequestBody ApiDtos.SaleRequest peticion, Authentication autenticacion) {
        List<SaleLineInput> items = peticion.items().stream()
            .map(item -> new SaleLineInput(item.productId(), item.quantity()))
            .toList();
        String usuario = actor(autenticacion);
        return idempotencia.ejecutar(usuario, claveIdempotencia, () -> {
            Sale venta = inventory.sell(
                new SellCommand(peticion.locationId(), items, peticion.paymentMethod(), usuario));
            return ResponseEntity.status(HttpStatus.CREATED).body(venta(venta));
        });
    }

    @Operation(summary = "Historial de movimientos de inventario")
    @GetMapping("/movements")
    public ApiDtos.MovementPage movements(
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int size) {
        InventoryQueries.Pagina<Movement> pagina = queries.movimientos(page, size, null, null);
        return new ApiDtos.MovementPage(
            pagina.items().stream().map(ApiInventoryController::movimiento).toList(),
            pagina.page(), pagina.size(), pagina.total(), pagina.totalPages());
    }

    @Operation(summary = "Auditoría de stock: suma de movimientos contra la existencia de cada lote")
    @GetMapping("/reconciliation")
    public ApiDtos.Reconciliation reconciliation() {
        return reconciliation.reconciliation();
    }

    @Operation(summary = "Token CSRF para las escrituras de la API (también en la cookie XSRF-TOKEN)")
    @GetMapping("/csrf")
    public ApiDtos.CsrfTokenResponse csrf(@Parameter(hidden = true) CsrfToken token) {
        return new ApiDtos.CsrfTokenResponse(token.getHeaderName(), token.getParameterName(), token.getToken());
    }

    // ------------------------------------------------------------- conversiones

    private static ApiDtos.ProductSummary resumen(InventoryQueries.StockRow fila) {
        Product producto = fila.product();
        return new ApiDtos.ProductSummary(
            producto.id, producto.sku, producto.name, producto.category, producto.unit,
            producto.minimumStock, producto.salePrice, producto.active,
            fila.physical(), fila.available(), fila.held(), fila.expired(),
            fila.status(), fila.places(), fila.nextExpiry());
    }

    private ApiDtos.ProductSummary resumen(Product producto, List<Lot> lotes) {
        LocalDate hoy = clock.today();
        BigDecimal fisico = suma(lotes, lote -> true);
        BigDecimal disponible = suma(lotes, lote -> InventoryService.available(lote, hoy));
        BigDecimal retenido = suma(lotes, lote -> "RETENIDO".equals(lote.quality)
            && (lote.expiresOn == null || !lote.expiresOn.isBefore(hoy)));
        BigDecimal vencido = suma(lotes, lote -> lote.expiresOn != null && lote.expiresOn.isBefore(hoy));
        String ubicaciones = lotes.stream()
            .filter(lote -> lote.quantity != null && lote.quantity.signum() > 0)
            .map(lote -> lote.location == null ? null : lote.location.name)
            .filter(Objects::nonNull)
            .distinct()
            .sorted()
            .collect(Collectors.joining(" · "));
        LocalDate proximoVencimiento = lotes.stream()
            .filter(lote -> InventoryService.available(lote, hoy))
            .map(lote -> lote.expiresOn)
            .filter(Objects::nonNull)
            .min(LocalDate::compareTo)
            .orElse(null);
        String estado = disponible.signum() == 0 ? "AGOTADO"
            : disponible.compareTo(producto.minimumStock) <= 0 ? "BAJO" : "NORMAL";
        return new ApiDtos.ProductSummary(
            producto.id, producto.sku, producto.name, producto.category, producto.unit,
            producto.minimumStock, producto.salePrice, producto.active,
            fisico, disponible, retenido, vencido, estado, ubicaciones, proximoVencimiento);
    }

    private ApiDtos.LotDetail detalle(Lot lote, boolean admin) {
        return new ApiDtos.LotDetail(
            lote.id, lote.code, lote.quantity, admin ? lote.unitCost : null, lote.receivedOn, lote.expiresOn,
            lote.quality,
            lote.location == null ? null : lote.location.id,
            lote.location == null ? null : lote.location.name,
            lote.supplier == null ? null : lote.supplier.id,
            lote.supplier == null ? null : lote.supplier.name,
            InventoryService.available(lote, clock.today()));
    }

    private static ApiDtos.StockAlert alerta(InventoryQueries.StockRow fila) {
        Product producto = fila.product();
        return new ApiDtos.StockAlert(producto.id, producto.sku, producto.name, producto.unit,
            fila.available(), producto.minimumStock, fila.status());
    }

    private static ApiDtos.ExpiryAlert vencimiento(Lot lote, LocalDate hoy) {
        long dias = ChronoUnit.DAYS.between(hoy, lote.expiresOn);
        return new ApiDtos.ExpiryAlert(
            lote.id, lote.code,
            lote.product == null ? null : lote.product.id,
            lote.product == null ? null : lote.product.name,
            lote.location == null ? null : lote.location.name,
            lote.quantity, lote.expiresOn, dias, lote.expiresOn.isBefore(hoy), lote.quality);
    }

    private static ApiDtos.SaleSummary venta(Sale venta) {
        return new ApiDtos.SaleSummary(venta.id, venta.createdAt, venta.actor, venta.paymentMethod,
            venta.total, venta.cancelled, venta.cancellationReason);
    }

    private static ApiDtos.MovementSummary movimiento(Movement movimiento) {
        Lot lote = movimiento.lot;
        return new ApiDtos.MovementSummary(
            movimiento.id, movimiento.createdAt, movimiento.kind, movimiento.quantity,
            movimiento.actor, movimiento.reason,
            lote == null ? null : lote.id,
            lote == null ? null : lote.code,
            lote == null || lote.product == null ? null : lote.product.id,
            lote == null || lote.product == null ? null : lote.product.name,
            lote == null || lote.location == null ? null : lote.location.name,
            movimiento.sale == null ? null : movimiento.sale.id);
    }

    private static BigDecimal suma(List<Lot> lotes, Predicate<Lot> filtro) {
        return lotes.stream()
            .filter(filtro)
            .map(lote -> lote.quantity == null ? BigDecimal.ZERO : lote.quantity)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static String actor(Authentication autenticacion) {
        return autenticacion == null || autenticacion.getName() == null ? "api" : autenticacion.getName();
    }

    /** El rol ADMIN llega como autoridad {@code ROLE_ADMIN} (ver SecurityConfig#users). */
    private static boolean esAdmin(Authentication autenticacion) {
        return autenticacion != null && autenticacion.getAuthorities().stream()
            .anyMatch(autoridad -> "ROLE_ADMIN".equals(autoridad.getAuthority()));
    }
}

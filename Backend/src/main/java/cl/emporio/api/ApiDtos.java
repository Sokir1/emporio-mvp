package cl.emporio.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Contratos JSON de la API REST versionada ({@code /api/v1}).
 *
 * <p>Son {@code record}s inmutables: la API expone exactamente estos tipos y no las
 * entidades JPA, de modo que el contrato público no cambia cuando cambia el modelo de
 * persistencia. Los nombres de los componentes son los nombres de las propiedades JSON.</p>
 */
public final class ApiDtos {

    private ApiDtos() {
    }

    // --------------------------------------------------------------- productos

    /** Fila de catálogo con los totales de stock calculados por {@code InventoryQueries}. */
    public record ProductSummary(
        Long id,
        String sku,
        String name,
        String category,
        String unit,
        BigDecimal minimumStock,
        BigDecimal salePrice,
        boolean active,
        BigDecimal physicalStock,
        BigDecimal availableStock,
        BigDecimal heldStock,
        BigDecimal expiredStock,
        String status,
        String locations,
        LocalDate nextExpiry
    ) {
    }

    public record LotDetail(
        Long id,
        String code,
        BigDecimal quantity,
        // Costo de compra: el controlador lo deja en null para quien no es ADMIN.
        // NON_NULL hace que el campo desaparezca de la respuesta en ese caso.
        @JsonInclude(JsonInclude.Include.NON_NULL)
        BigDecimal unitCost,
        LocalDate receivedOn,
        LocalDate expiresOn,
        String quality,
        Long locationId,
        String location,
        Long supplierId,
        String supplier,
        boolean available
    ) {
    }

    public record ProductDetail(ProductSummary product, List<LotDetail> lots) {

        public ProductDetail {
            lots = inmutable(lots);
        }
    }

    public record ProductPage(List<ProductSummary> items, int page, int size, long total, int totalPages) {

        public ProductPage {
            items = inmutable(items);
        }
    }

    // ----------------------------------------------------------------- alertas

    public record StockAlert(
        Long productId,
        String sku,
        String name,
        String unit,
        BigDecimal availableStock,
        BigDecimal minimumStock,
        String status
    ) {
    }

    public record ExpiryAlert(
        Long lotId,
        String code,
        Long productId,
        String productName,
        String location,
        BigDecimal quantity,
        LocalDate expiresOn,
        long daysUntilExpiry,
        boolean expired,
        String quality
    ) {
    }

    public record Alerts(
        LocalDate today,
        List<StockAlert> lowStock,
        List<ExpiryAlert> expiringSoon
    ) {

        public Alerts {
            lowStock = inmutable(lowStock);
            expiringSoon = inmutable(expiringSoon);
        }
    }

    // ------------------------------------------------------------------ ventas

    public record SaleLineRequest(
        @NotNull(message = "El producto es obligatorio.")
        Long productId,
        @NotNull(message = "La cantidad es obligatoria.")
        @DecimalMin(value = "0.001", message = "La cantidad debe ser mayor que cero.")
        BigDecimal quantity
    ) {
    }

    public record SaleRequest(
        @NotNull(message = "La ubicación es obligatoria.")
        Long locationId,
        @NotEmpty(message = "Agrega al menos un producto a la venta.")
        @Size(max = 50, message = "Una venta admite hasta 50 productos.")
        List<@Valid @NotNull SaleLineRequest> items,
        @NotBlank(message = "El medio de pago es obligatorio.")
        String paymentMethod
    ) {

        public SaleRequest {
            items = inmutable(items);
        }
    }

    public record SaleSummary(
        Long id,
        LocalDateTime createdAt,
        String actor,
        String paymentMethod,
        BigDecimal total,
        boolean cancelled,
        String cancellationReason
    ) {
    }

    public record SalePage(List<SaleSummary> items, int page, int size, long total, int totalPages) {

        public SalePage {
            items = inmutable(items);
        }
    }

    // ------------------------------------------------------------- movimientos

    public record MovementSummary(
        Long id,
        LocalDateTime createdAt,
        String kind,
        BigDecimal quantity,
        String actor,
        String reason,
        Long lotId,
        String lotCode,
        Long productId,
        String productName,
        String location,
        Long saleId
    ) {
    }

    public record MovementPage(List<MovementSummary> items, int page, int size, long total, int totalPages) {

        public MovementPage {
            items = inmutable(items);
        }
    }

    // ------------------------------------------------------------ conciliación

    public record ReconciliationDiscrepancy(
        Long lotId,
        String lotCode,
        Long productId,
        String productName,
        BigDecimal lotQuantity,
        BigDecimal movementSum,
        BigDecimal difference
    ) {
    }

    /** Resultado de la auditoría de stock: {@code sum(movements.quantity) == lot.quantity}. */
    public record Reconciliation(
        boolean consistent,
        int checkedLots,
        List<ReconciliationDiscrepancy> discrepancies
    ) {

        public Reconciliation {
            discrepancies = inmutable(discrepancies);
        }
    }

    // -------------------------------------------------------------------- CSRF

    /** Entrega el token CSRF que un cliente debe reenviar en la cabecera para escribir. */
    public record CsrfTokenResponse(String headerName, String parameterName, String token) {
    }

    /**
     * Copia defensiva inmutable de una lista de un DTO.
     *
     * <p>Un {@code record} con un componente {@code List} no es inmutable por sí solo: si
     * guardara la referencia recibida, el llamador podría modificar la respuesta ya emitida.
     * Se conserva la posibilidad de elementos nulos para que Bean Validation pueda informar
     * un elemento inválido como 400 y no como una excepción al construir el DTO.</p>
     */
    private static <T> List<T> inmutable(List<T> valores) {
        return valores == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(valores));
    }
}

package cl.emporio.service.command;

import java.math.BigDecimal;

/** Línea solicitada de una venta: producto y cantidad, validados por el servicio. */
public record SaleLineInput(Long productId, BigDecimal quantity) {
}

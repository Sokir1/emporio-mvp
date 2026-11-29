package cl.emporio.service.command;

import java.math.BigDecimal;
import java.time.LocalDate;

/** Entrada de un lote al inventario, con su trazabilidad y el actor que la registra. */
public record ReceiveLotCommand(Long productId, Long locationId, Long supplierId, String code,
                                BigDecimal quantity, BigDecimal unitCost, LocalDate receivedOn,
                                LocalDate expiresOn, String quality, String reason, String actor) {
}

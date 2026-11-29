package cl.emporio.service.command;

import java.math.BigDecimal;

/** Traslado de cantidad desde un lote hacia otra ubicación. */
public record TransferCommand(Long lotId, Long destinationId, BigDecimal amount, String reason, String actor) {
}

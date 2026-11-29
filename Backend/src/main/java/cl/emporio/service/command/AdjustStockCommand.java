package cl.emporio.service.command;

import java.math.BigDecimal;

/** Ajuste de stock de un lote a la cantidad contada físicamente. */
public record AdjustStockCommand(Long lotId, BigDecimal counted, String reason, String actor) {
}

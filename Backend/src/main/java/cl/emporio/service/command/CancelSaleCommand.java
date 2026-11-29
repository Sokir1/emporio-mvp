package cl.emporio.service.command;

/** Anulación de una venta con su motivo obligatorio y el actor que la ejecuta. */
public record CancelSaleCommand(Long saleId, String reason, String actor) {
}

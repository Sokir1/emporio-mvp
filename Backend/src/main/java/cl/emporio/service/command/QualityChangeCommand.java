package cl.emporio.service.command;

/** Cambio del estado de calidad de un lote a {@code APTO} o {@code RETENIDO}. */
public record QualityChangeCommand(Long lotId, String quality, String reason, String actor) {
}

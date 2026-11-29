package cl.emporio.service.command;

/** Datos de alta o edición de una ubicación. El {@code id} nulo significa alta. */
public record LocationCommand(Long id, String name, String description) {
}

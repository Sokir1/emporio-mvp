package cl.emporio.service.command;

/** Datos de alta o edición de un proveedor. El {@code id} nulo significa alta. */
public record SupplierCommand(Long id, String name, String contact, String phone, String notes) {
}

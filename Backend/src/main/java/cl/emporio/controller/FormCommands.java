package cl.emporio.controller;

import cl.emporio.service.command.*;

/**
 * Traduce los formularios MVC a los comandos inmutables de {@code InventoryService}.
 * Es el único punto que conoce ambos lados: así el servicio no importa nada de
 * {@code cl.emporio.controller} y la web conserva sus anotaciones de Bean Validation.
 */
public final class FormCommands {

    private FormCommands() {}

    public static ProductCommand product(Long id, Forms.ProductForm f) {
        return new ProductCommand(id, f.sku, f.name, f.category, f.unit,
            f.minimumStock, f.salePrice, f.description);
    }

    public static LocationCommand location(Long id, Forms.LocationForm f) {
        return new LocationCommand(id, f.name, f.description);
    }

    public static SupplierCommand supplier(Long id, Forms.SupplierForm f) {
        return new SupplierCommand(id, f.name, f.contact, f.phone, f.notes);
    }

    public static ReceiveLotCommand receive(Forms.ReceiptForm f, String actor) {
        return new ReceiveLotCommand(f.productId, f.locationId, f.supplierId, f.code,
            f.quantity, f.unitCost, f.receivedOn, f.expiresOn, f.quality, f.reason, actor);
    }

    public static UserCommand user(Forms.UserForm f) {
        return new UserCommand(f.username, f.displayName, f.password, f.role);
    }

    public static PasswordChangeCommand passwordChange(String username, String currentPassword,
                                                       String newPassword, String confirmation) {
        return new PasswordChangeCommand(username, currentPassword, newPassword, confirmation);
    }
}

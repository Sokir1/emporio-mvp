package cl.emporio;

import cl.emporio.model.Lot;
import cl.emporio.model.Location;
import cl.emporio.model.Product;
import cl.emporio.model.Sale;
import cl.emporio.model.Supplier;
import cl.emporio.service.BusinessClock;
import cl.emporio.service.InventoryService;
import cl.emporio.service.command.LocationCommand;
import cl.emporio.service.command.ProductCommand;
import cl.emporio.service.command.ReceiveLotCommand;
import cl.emporio.service.command.SaleLineInput;
import cl.emporio.service.command.SellCommand;
import cl.emporio.service.command.SupplierCommand;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Datos de prueba válidos por defecto. Los tests solo declaran lo que difiere
 * de un producto, lote, ubicación o proveedor normal.
 */
class Factory {
    static final String ACTOR = "admin";

    private final InventoryService inventory;
    private final BusinessClock clock;
    private int sequence;

    Factory(InventoryService inventory, BusinessClock clock) {
        this.inventory = inventory;
        this.clock = clock;
    }

    Location location(String name) {
        return inventory.saveLocation(new LocationCommand(null, name, "Referencia de " + name));
    }

    Supplier supplier(String name) {
        return inventory.saveSupplier(new SupplierCommand(null, name, "Contacto " + name,
            "+56 9 1234 5678", "Proveedor de prueba"));
    }

    Product product() {
        int n = ++sequence;
        return product("P" + n, "kg", "Frutos secos", "1001");
    }

    Product product(String sku, String unit) {
        return product(sku, unit, "Frutos secos", "1001");
    }

    Product product(String sku, String unit, String category, String salePrice) {
        return inventory.saveProduct(productCommand(sku, unit, category, salePrice));
    }

    ProductCommand productCommand(String sku, String unit) {
        return productCommand(sku, unit, "Frutos secos", "1001");
    }

    ProductCommand productCommand(String sku, String unit, String category, String salePrice) {
        return productCommand(null, sku, unit, category, salePrice);
    }

    ProductCommand productCommand(Long id, String sku, String unit, String category, String salePrice) {
        return new ProductCommand(id, sku, "Producto " + sku, category, unit,
            BigDecimal.ZERO, new BigDecimal(salePrice), "Producto de prueba");
    }

    ProductCommand withId(Long id, ProductCommand command) {
        return new ProductCommand(id, command.sku(), command.name(), command.category(), command.unit(),
            command.minimumStock(), command.salePrice(), command.description());
    }

    ReceiveLotCommand receiptCommand(Product product, Location location, String code, String quantity,
                                     LocalDate expiresOn) {
        return receiptCommand(product, location, null, code, quantity, clock.today(), expiresOn,
            "APTO", "Recepción " + code);
    }

    ReceiveLotCommand receiptCommand(Product product, Location location, Long supplierId, String code,
                                     String quantity, LocalDate receivedOn, LocalDate expiresOn,
                                     String quality, String reason) {
        return new ReceiveLotCommand(product.id, location.id, supplierId, code, n(quantity), n("500"),
            receivedOn, expiresOn, quality, reason, ACTOR);
    }

    Lot receipt(Product product, Location location, String code, String quantity, LocalDate expiresOn) {
        return receipt(product, location, code, quantity, clock.today(), expiresOn, "APTO");
    }

    Lot receipt(Product product, Location location, String code, String quantity, LocalDate receivedOn, LocalDate expiresOn) {
        return receipt(product, location, code, quantity, receivedOn, expiresOn, "APTO");
    }

    Lot receipt(Product product, Location location, String code, String quantity, LocalDate expiresOn, String quality) {
        return receipt(product, location, code, quantity, clock.today(), expiresOn, quality);
    }

    Lot receipt(Product product, Location location, String code, String quantity, LocalDate receivedOn,
                LocalDate expiresOn, String quality) {
        return inventory.receive(receiptCommand(product, location, null, code, quantity,
            receivedOn, expiresOn, quality, "Recepción " + code));
    }

    Sale sell(Location location, Product product, String quantity) {
        return sell(location, product, quantity, "cajera");
    }

    Sale sell(Location location, Product product, String quantity, String actor) {
        return inventory.sell(new SellCommand(location.id,
            List.of(new SaleLineInput(product.id, n(quantity))), "EFECTIVO", actor));
    }

    Sale sell(Location location, String payment, String actor, SaleLineInput... items) {
        return inventory.sell(new SellCommand(location.id, List.of(items), payment, actor));
    }

    static BigDecimal n(String value) {
        return new BigDecimal(value);
    }
}

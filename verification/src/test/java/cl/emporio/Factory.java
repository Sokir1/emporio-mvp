package cl.emporio;

import cl.emporio.controller.Forms;
import cl.emporio.model.Lot;
import cl.emporio.model.Location;
import cl.emporio.model.Product;
import cl.emporio.model.Sale;
import cl.emporio.model.Supplier;
import cl.emporio.service.BusinessClock;
import cl.emporio.service.InventoryService;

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
        Forms.LocationForm form = new Forms.LocationForm();
        form.name = name;
        form.description = "Referencia de " + name;
        return inventory.saveLocation(null, form);
    }

    Supplier supplier(String name) {
        Forms.SupplierForm form = new Forms.SupplierForm();
        form.name = name;
        form.contact = "Contacto " + name;
        form.phone = "+56 9 1234 5678";
        form.notes = "Proveedor de prueba";
        return inventory.saveSupplier(null, form);
    }

    Product product() {
        int n = ++sequence;
        return product("P" + n, "kg", "Frutos secos", "1001");
    }

    Product product(String sku, String unit) {
        return product(sku, unit, "Frutos secos", "1001");
    }

    Product product(String sku, String unit, String category, String salePrice) {
        return inventory.saveProduct(null, productForm(sku, unit, category, salePrice));
    }

    Forms.ProductForm productForm(String sku, String unit) {
        return productForm(sku, unit, "Frutos secos", "1001");
    }

    Forms.ProductForm productForm(String sku, String unit, String category, String salePrice) {
        Forms.ProductForm form = new Forms.ProductForm();
        form.sku = sku;
        form.name = "Producto " + sku;
        form.category = category;
        form.unit = unit;
        form.minimumStock = BigDecimal.ZERO;
        form.salePrice = new BigDecimal(salePrice);
        form.description = "Producto de prueba";
        return form;
    }

    Forms.ReceiptForm receiptForm(Product product, Location location, String code, String quantity, LocalDate expiresOn) {
        Forms.ReceiptForm form = new Forms.ReceiptForm();
        form.productId = product.id;
        form.locationId = location.id;
        form.code = code;
        form.quantity = n(quantity);
        form.unitCost = n("500");
        form.receivedOn = clock.today();
        form.expiresOn = expiresOn;
        form.quality = "APTO";
        form.reason = "Recepción " + code;
        return form;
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
        Forms.ReceiptForm form = receiptForm(product, location, code, quantity, expiresOn);
        form.receivedOn = receivedOn;
        form.quality = quality;
        return inventory.receive(form, ACTOR);
    }

    Sale sell(Location location, Product product, String quantity) {
        return sell(location, product, quantity, "cajera");
    }

    Sale sell(Location location, Product product, String quantity, String actor) {
        return inventory.sell(location.id, List.of(new InventoryService.SaleItem(product.id, n(quantity))), "EFECTIVO", actor);
    }

    Sale sell(Location location, String payment, String actor, InventoryService.SaleItem... items) {
        return inventory.sell(location.id, List.of(items), payment, actor);
    }

    static BigDecimal n(String value) {
        return new BigDecimal(value);
    }
}

package cl.emporio.service.command;

import java.math.BigDecimal;

/**
 * Datos de alta o edición de un producto. El {@code id} nulo significa alta.
 * Las validaciones de dominio (SKU, catálogo, precio y cantidad) viven en
 * {@code InventoryService}; este record solo transporta los datos de forma inmutable.
 */
public record ProductCommand(Long id, String sku, String name, String category, String unit,
                             BigDecimal minimumStock, BigDecimal salePrice, String description) {
}

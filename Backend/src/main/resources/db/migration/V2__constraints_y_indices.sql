-- V2 · Restricciones de integridad e índices de rendimiento
--
-- Migración aditiva: no modifica ni elimina objetos de V1. Primero endurece
-- con CHECK las columnas que antes solo validaba Java (medio de pago de la
-- venta y tipo de movimiento); el resto de las reglas numéricas y de dominio
-- ya venían en V1 y se mantienen:
--   products.unit IN ('kg','unidad'), products.minimum_stock/sale_price >= 0,
--   lots.quantity/unit_cost >= 0, lots.quality IN ('APTO','RETENIDO'),
--   sales.total >= 0, sale_lines.quantity > 0 y app_users.role IN (...).
--
-- Después agrega índices compuestos para FEFO y para el historial paginado.
-- CREATE INDEX IF NOT EXISTS es soportado por MariaDB 11.4 y por H2 2.x (el
-- motor de las pruebas); las restricciones se aplican una sola vez porque
-- Flyway versiona la migración. Las columnas se verificaron contra
-- V1__inventario.sql: los nombres reales son expires_on y received_on.

-- ---------------------------------------------------------------------------
-- 1. Restricciones de integridad
-- ---------------------------------------------------------------------------

-- La categoría la validaba InventoryService.saveProduct() contra CATEGORIES.
ALTER TABLE products
    ADD CONSTRAINT ck_product_category
        CHECK (category IN ('Frutos secos','Quesos','Semillas','Deshidratados','Otros'));

-- El medio de pago lo validaba InventoryService.sell() en Java.
ALTER TABLE sales
    ADD CONSTRAINT ck_sale_payment_method
        CHECK (payment_method IN ('EFECTIVO','TARJETA','TRANSFERENCIA'));

-- El tipo de movimiento lo generaba InventoryService.audit() en Java.
ALTER TABLE movements
    ADD CONSTRAINT ck_movement_kind
        CHECK (kind IN ('ENTRADA','VENTA','TRASLADO SALIDA','TRASLADO ENTRADA','AJUSTE','CALIDAD','ANULACIÓN'));

-- ---------------------------------------------------------------------------
-- 2. Índices para FEFO y consultas de la bodega
-- ---------------------------------------------------------------------------

-- FEFO completo: producto + ubicación + calidad, ordenado por vencimiento y
-- recepción y desempatando por id. Acelera la selección de lotes vendibles de
-- un producto en una ubicación (la consulta recorre este índice sin ordenar).
CREATE INDEX IF NOT EXISTS ix_lot_fefo_completo
    ON lots (product_id, location_id, quality, expires_on, received_on, id);

-- Filtros de bodega: calidad y vencimiento sin recorrer la tabla.
CREATE INDEX IF NOT EXISTS ix_lot_quality_expiry
    ON lots (quality, expires_on);

-- Detalle de producto y alertas: lotes de un producto por vencimiento.
CREATE INDEX IF NOT EXISTS ix_lot_product_expiry_received
    ON lots (product_id, expires_on, received_on);

-- Bodega y traslados: filtra existencias por ubicación sin recorrer la tabla.
CREATE INDEX IF NOT EXISTS ix_lot_location
    ON lots (location_id);

-- ---------------------------------------------------------------------------
-- 3. Índices para historiales paginados y filtrados
-- ---------------------------------------------------------------------------

-- Listado de ventas: las más recientes primero y el rango de fechas.
CREATE INDEX IF NOT EXISTS ix_sale_created_desc
    ON sales (created_at DESC);

-- Historial filtrado por estado (registradas/anuladas) y fecha.
CREATE INDEX IF NOT EXISTS ix_sale_cancelled_created
    ON sales (cancelled, created_at);

-- Historial filtrado por medio de pago y fecha.
CREATE INDEX IF NOT EXISTS ix_sale_payment_created
    ON sales (payment_method, created_at DESC);

-- Detalle de venta y anulación: carga las líneas de una venta por su FK.
CREATE INDEX IF NOT EXISTS ix_sale_line_sale
    ON sale_lines (sale_id);

-- Historial general y de producto ordenado por fecha descendente.
CREATE INDEX IF NOT EXISTS ix_movement_created_desc
    ON movements (created_at DESC);

-- Historial filtrado por tipo de movimiento y fecha.
CREATE INDEX IF NOT EXISTS ix_movement_kind_created
    ON movements (kind, created_at DESC);

-- Movimientos por lote: auditoría y detalle de producto.
CREATE INDEX IF NOT EXISTS ix_movement_lot
    ON movements (lot_id);

-- Catálogo: filtra productos activos/archivados y ordena por nombre.
CREATE INDEX IF NOT EXISTS ix_product_active_name
    ON products (active, name);

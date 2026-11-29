-- V3 · Restricciones de integridad e índices nuevos
--
-- Migración aditiva y compatible con instalaciones existentes: V2 conserva
-- los índices originales (V2__indices_y_paginacion.sql) para que MariaDB no
-- detecte un checksum distinto al actualizar una base ya migrada. V3 agrega
-- solo lo nuevo: los CHECK de dominio que antes validaba Java y los índices
-- que todavía no existen (los de V2 no se repiten para evitar duplicados).
--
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
-- 2. Índices nuevos (los de V2 ya existen y no se repiten)
-- ---------------------------------------------------------------------------

-- FEFO completo: producto + ubicación + calidad, ordenado por vencimiento y
-- recepción y desempatando por id. Acelera la selección de lotes vendibles de
-- un producto en una ubicación (la consulta recorre este índice sin ordenar).
CREATE INDEX IF NOT EXISTS ix_lot_fefo_completo
    ON lots (product_id, location_id, quality, expires_on, received_on, id);

-- Filtros de bodega: calidad y vencimiento sin recorrer la tabla.
-- (V2 ya cubre producto+vencimiento y ubicación; este cubre calidad.)
CREATE INDEX IF NOT EXISTS ix_lot_quality_expiry
    ON lots (quality, expires_on);

-- Historial filtrado por medio de pago y fecha.
CREATE INDEX IF NOT EXISTS ix_sale_payment_created
    ON sales (payment_method, created_at DESC);

-- Historial filtrado por tipo de movimiento y fecha.
CREATE INDEX IF NOT EXISTS ix_movement_kind_created
    ON movements (kind, created_at DESC);

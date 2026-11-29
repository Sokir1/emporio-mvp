-- V2 · Índices de rendimiento y soporte de paginación
--
-- Migración aditiva: no modifica ni elimina objetos de V1. Se usa
-- CREATE INDEX IF NOT EXISTS, soportado por MariaDB 11.4 y por H2 2.x
-- (el motor de las pruebas), de modo que aplicarla dos veces no falla.
-- Los índices DESC son respetados por MariaDB 11.4; en versiones anteriores
-- el motor los acepta y los trata como ascendentes, sin romper la migración.

-- FEFO y detalle de producto: acelera las consultas que recorren los lotes de
-- un producto ordenados por vencimiento/recepción, por ejemplo
--   SELECT ... FROM lots WHERE product_id = ? ORDER BY expires_on, received_on
--   (stock por producto, selección FEFO y alertas de vencimiento).
CREATE INDEX IF NOT EXISTS ix_lot_product_expiry_received
    ON lots (product_id, expires_on, received_on);

-- Bodega y traslados: filtra existencias por ubicación sin recorrer la tabla.
--   SELECT ... FROM lots WHERE location_id = ? AND quantity > 0
CREATE INDEX IF NOT EXISTS ix_lot_location
    ON lots (location_id);

-- Listado de ventas: la pantalla muestra las ventas más recientes primero.
--   SELECT ... FROM sales ORDER BY created_at DESC LIMIT ?, ?
CREATE INDEX IF NOT EXISTS ix_sale_created_desc
    ON sales (created_at DESC);

-- Detalle de venta y anulación: carga las líneas de una venta por su FK.
--   SELECT ... FROM sale_lines WHERE sale_id = ?
CREATE INDEX IF NOT EXISTS ix_sale_line_sale
    ON sale_lines (sale_id);

-- Historial de movimientos: portada y listado paginado por fecha descendente.
--   SELECT ... FROM movements ORDER BY created_at DESC LIMIT ?, ?
CREATE INDEX IF NOT EXISTS ix_movement_created_desc
    ON movements (created_at DESC);

-- Movimientos por lote: auditoría y detalle de producto.
--   SELECT ... FROM movements WHERE lot_id = ? ORDER BY created_at DESC
CREATE INDEX IF NOT EXISTS ix_movement_lot
    ON movements (lot_id);

-- Catálogo: filtra productos activos/archivados y ordena por nombre.
--   SELECT ... FROM products WHERE active = ? ORDER BY name
CREATE INDEX IF NOT EXISTS ix_product_active_name
    ON products (active, name);

-- Ventas anuladas: permite separar o excluir anuladas por fecha.
--   SELECT ... FROM sales WHERE cancelled = ? ORDER BY created_at
CREATE INDEX IF NOT EXISTS ix_sale_cancelled_created
    ON sales (cancelled, created_at);

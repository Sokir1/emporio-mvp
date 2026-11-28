-- Emporio · datos de demostración (inventario inicial).
-- No crea usuarios: el administrador lo crea Bootstrap al primer arranque
-- usando ADMIN_USERNAME / ADMIN_PASSWORD.
-- Es idempotente: se puede ejecutar varias veces sin duplicar registros.
-- Uso: .\scripts\docker.ps1 seed

SET NAMES utf8mb4;
START TRANSACTION;

INSERT INTO locations (name, description) VALUES
  ('Bodega principal', 'Estantería A, junto a la cámara de frío')
ON DUPLICATE KEY UPDATE description = VALUES(description);

INSERT INTO locations (name, description) VALUES
  ('Mostrador', 'Vitrina de venta directa al público')
ON DUPLICATE KEY UPDATE description = VALUES(description);

INSERT INTO suppliers (name, contact, phone, notes)
SELECT 'Frutos del Limarí', 'María Pizarro', '+56 9 6123 4567', 'Nueces y almendras de la temporada'
WHERE NOT EXISTS (SELECT 1 FROM suppliers WHERE name = 'Frutos del Limarí');

INSERT INTO suppliers (name, contact, phone, notes)
SELECT 'Quesería Los Andes', 'Pedro Molina', '+56 9 7456 1234', 'Queso mantecoso de producción familiar'
WHERE NOT EXISTS (SELECT 1 FROM suppliers WHERE name = 'Quesería Los Andes');

INSERT INTO products (sku, name, category, unit, minimum_stock, sale_price, active, description) VALUES
  ('ALM-001', 'Almendra natural', 'Frutos secos', 'kg', 5.000, 12990, TRUE, 'Almendra sin sal, selección de la temporada'),
  ('NUE-001', 'Nogal mariposa', 'Frutos secos', 'kg', 4.000, 15990, TRUE, 'Nuez mariposa extra clara'),
  ('QUE-001', 'Queso mantecoso', 'Quesos', 'kg', 3.000, 10990, TRUE, 'Queso mantecoso de vaca'),
  ('SEM-001', 'Semilla de chía', 'Semillas', 'kg', 2.000, 6990, TRUE, 'Chía negra a granel'),
  ('DAT-001', 'Dátil deshidratado', 'Deshidratados', 'unidad', 20.000, 350, TRUE, 'Dátil con hueso, venta por unidad')
ON DUPLICATE KEY UPDATE
  name = VALUES(name), category = VALUES(category), unit = VALUES(unit),
  minimum_stock = VALUES(minimum_stock), sale_price = VALUES(sale_price),
  description = VALUES(description);

INSERT INTO lots (product_id, location_id, supplier_id, code, quantity, unit_cost, received_on, expires_on, quality)
SELECT p.id, l.id, s.id, 'ALM-2026-01', 12.500, 8990,
       DATE_SUB(CURDATE(), INTERVAL 20 DAY), DATE_ADD(CURDATE(), INTERVAL 150 DAY), 'APTO'
FROM products p, locations l, suppliers s
WHERE p.sku = 'ALM-001' AND l.name = 'Bodega principal' AND s.name = 'Frutos del Limarí'
  AND NOT EXISTS (SELECT 1 FROM lots x WHERE x.code = 'ALM-2026-01' AND x.product_id = p.id);

INSERT INTO lots (product_id, location_id, supplier_id, code, quantity, unit_cost, received_on, expires_on, quality)
SELECT p.id, l.id, s.id, 'NUE-2026-01', 8.000, 11990,
       DATE_SUB(CURDATE(), INTERVAL 15 DAY), DATE_ADD(CURDATE(), INTERVAL 120 DAY), 'APTO'
FROM products p, locations l, suppliers s
WHERE p.sku = 'NUE-001' AND l.name = 'Bodega principal' AND s.name = 'Frutos del Limarí'
  AND NOT EXISTS (SELECT 1 FROM lots x WHERE x.code = 'NUE-2026-01' AND x.product_id = p.id);

INSERT INTO lots (product_id, location_id, supplier_id, code, quantity, unit_cost, received_on, expires_on, quality)
SELECT p.id, l.id, s.id, 'QUE-2026-01', 6.500, 7490,
       DATE_SUB(CURDATE(), INTERVAL 10 DAY), DATE_ADD(CURDATE(), INTERVAL 21 DAY), 'APTO'
FROM products p, locations l, suppliers s
WHERE p.sku = 'QUE-001' AND l.name = 'Bodega principal' AND s.name = 'Quesería Los Andes'
  AND NOT EXISTS (SELECT 1 FROM lots x WHERE x.code = 'QUE-2026-01' AND x.product_id = p.id);

INSERT INTO lots (product_id, location_id, supplier_id, code, quantity, unit_cost, received_on, expires_on, quality)
SELECT p.id, l.id, s.id, 'QUE-2026-02', 2.000, 7490,
       DATE_SUB(CURDATE(), INTERVAL 8 DAY), DATE_ADD(CURDATE(), INTERVAL 45 DAY), 'RETENIDO'
FROM products p, locations l, suppliers s
WHERE p.sku = 'QUE-001' AND l.name = 'Mostrador' AND s.name = 'Quesería Los Andes'
  AND NOT EXISTS (SELECT 1 FROM lots x WHERE x.code = 'QUE-2026-02' AND x.product_id = p.id);

INSERT INTO lots (product_id, location_id, supplier_id, code, quantity, unit_cost, received_on, expires_on, quality)
SELECT p.id, l.id, NULL, 'SEM-2026-01', 3.250, 4200,
       DATE_SUB(CURDATE(), INTERVAL 25 DAY), DATE_ADD(CURDATE(), INTERVAL 180 DAY), 'APTO'
FROM products p, locations l
WHERE p.sku = 'SEM-001' AND l.name = 'Bodega principal'
  AND NOT EXISTS (SELECT 1 FROM lots x WHERE x.code = 'SEM-2026-01' AND x.product_id = p.id);

INSERT INTO lots (product_id, location_id, supplier_id, code, quantity, unit_cost, received_on, expires_on, quality)
SELECT p.id, l.id, NULL, 'DAT-2026-01', 40.000, 210,
       DATE_SUB(CURDATE(), INTERVAL 30 DAY), DATE_ADD(CURDATE(), INTERVAL 90 DAY), 'APTO'
FROM products p, locations l
WHERE p.sku = 'DAT-001' AND l.name = 'Mostrador'
  AND NOT EXISTS (SELECT 1 FROM lots x WHERE x.code = 'DAT-2026-01' AND x.product_id = p.id);

INSERT INTO movements (lot_id, sale_id, created_at, kind, quantity, actor, reason)
SELECT l.id, NULL, NOW(6), 'ENTRADA', l.quantity, 'admin', 'Carga de demostración'
FROM lots l
WHERE l.code IN ('ALM-2026-01', 'NUE-2026-01', 'QUE-2026-01', 'QUE-2026-02', 'SEM-2026-01', 'DAT-2026-01')
  AND NOT EXISTS (SELECT 1 FROM movements m WHERE m.lot_id = l.id AND m.reason = 'Carga de demostración');

COMMIT;

SELECT 'Datos de demostración cargados.' AS resultado;
SELECT p.sku, p.name, l.code, l.quantity, l.quality, l.expires_on
FROM lots l JOIN products p ON p.id = l.product_id
WHERE l.code IN ('ALM-2026-01', 'NUE-2026-01', 'QUE-2026-01', 'QUE-2026-02', 'SEM-2026-01', 'DAT-2026-01')
ORDER BY p.sku, l.code;

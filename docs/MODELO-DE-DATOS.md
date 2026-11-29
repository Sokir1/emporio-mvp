# Modelo de datos

Diccionario del esquema de Emporio. La fuente de verdad es [`Backend/src/main/resources/db/migration/V1__inventario.sql`](../Backend/src/main/resources/db/migration/V1__inventario.sql), con los índices en [`V2__indices_y_paginacion.sql`](../Backend/src/main/resources/db/migration/V2__indices_y_paginacion.sql) y el endurecimiento en [`V3__constraints_y_indices.sql`](../Backend/src/main/resources/db/migration/V3__constraints_y_indices.sql); este documento lo traduce a una tabla legible y señala las reglas que viven en la aplicación. Si hay una diferencia, manda la migración.

## Convenciones

- `BIGINT AUTO_INCREMENT` es la clave primaria de todas las tablas; no hay claves naturales salvo las restricciones `UNIQUE` indicadas.
- `BOOLEAN` es el alias de MariaDB para `TINYINT(1)`. No hay columnas de fecha con zona horaria: `DATETIME(6)` guarda fecha y hora con microsegundos, y la aplicación las escribe en `America/Santiago`.
- Los `DECIMAL` de cantidades usan escala 3; los de dinero usan escala 0 (pesos chilenos enteros).
- Las claves foráneas no declaran `ON DELETE` ni `ON UPDATE`: InnoDB aplica `RESTRICT` por defecto. No hay borrados en cascada.
- La migración no fija el `CHARACTER SET`; las tablas heredan el de la base. La instalación debe crearse en `utf8mb4`.
- `NULL` significa “sin dato”; en varias columnas de texto la aplicación guarda `''` en lugar de `NULL` porque los formularios opcionales se normalizan a cadena vacía.

## Resumen de tablas

| Tabla | Propósito | Clave foránea |
| --- | --- | --- |
| `app_users` | Cuentas y roles de acceso | Ninguna |
| `products` | Catálogo y precio de venta | Ninguna |
| `locations` | Lugares físicos de bodega | Ninguna |
| `suppliers` | Proveedores de los lotes | Ninguna |
| `lots` | Existencias por lote, ubicación y vencimiento | `products`, `locations`, `suppliers` |
| `sales` | Cabecera de cada venta | Ninguna |
| `sale_lines` | Tramos de una venta, uno por lote consumido | `sales`, `lots` |
| `movements` | Auditoría de cada cambio de stock | `lots`, `sales` |

## `app_users`

| Columna | Tipo | Nulo | Default | Descripción |
| --- | --- | --- | --- | --- |
| `id` | `BIGINT AUTO_INCREMENT` | No | — | Clave primaria |
| `username` | `VARCHAR(80)` | No | — | Nombre de usuario, único; la aplicación lo guarda en minúsculas |
| `display_name` | `VARCHAR(120)` | No | — | Nombre visible en la interfaz |
| `password_hash` | `VARCHAR(100)` | No | — | Hash BCrypt; nunca se guarda la contraseña |
| `role` | `VARCHAR(15)` | No | — | `ADMIN` o `VENTAS` (`ck_user_role`) |
| `enabled` | `BOOLEAN` | No | `TRUE` | Cuenta habilitada; Spring Security la deshabilita si es `FALSE` |

Restricciones: `PRIMARY KEY (id)`, `UNIQUE (username)`, `CHECK (role IN ('ADMIN','VENTAS'))`. No hay relación con ventas ni movimientos: el actor se guarda como texto en esas tablas.

## `products`

| Columna | Tipo | Nulo | Default | Descripción |
| --- | --- | --- | --- | --- |
| `id` | `BIGINT AUTO_INCREMENT` | No | — | Clave primaria |
| `sku` | `VARCHAR(40)` | No | — | Código único; se normaliza a mayúsculas y admite letras, números, `_` y `-` |
| `name` | `VARCHAR(120)` | No | — | Nombre del producto |
| `category` | `VARCHAR(40)` | No | — | Categoría de la lista fija de la aplicación (`ck_product_category` desde V3) |
| `unit` | `VARCHAR(10)` | No | — | `kg` o `unidad` (`ck_product_unit`) |
| `minimum_stock` | `DECIMAL(12,3)` | No | — | Stock mínimo para la alerta de reposición; mayor o igual a cero |
| `sale_price` | `DECIMAL(12,0)` | No | — | Precio unitario en CLP entero; mayor o igual a cero |
| `active` | `BOOLEAN` | No | `TRUE` | Producto visible y vendible; se archiva cuando no tiene existencias |
| `description` | `VARCHAR(500)` | Sí | `NULL` | Descripción libre |

Restricciones: `PRIMARY KEY (id)`, `UNIQUE (sku)`, `CHECK (unit IN ('kg','unidad'))`, `CHECK (minimum_stock >= 0 AND sale_price >= 0)`. La categoría tiene `CHECK (category IN ('Frutos secos','Quesos','Semillas','Deshidratados','Otros'))` (`ck_product_category`, agregado en V3).

## `locations`

| Columna | Tipo | Nulo | Default | Descripción |
| --- | --- | --- | --- | --- |
| `id` | `BIGINT AUTO_INCREMENT` | No | — | Clave primaria |
| `name` | `VARCHAR(80)` | No | — | Nombre único del lugar (por ejemplo, “Sala” o “Cámara”) |
| `description` | `VARCHAR(250)` | No | — | Referencia para encontrar la mercadería |

Restricciones: `PRIMARY KEY (id)`, `UNIQUE (name)`. La aplicación exige que la descripción no esté vacía.

## `suppliers`

| Columna | Tipo | Nulo | Default | Descripción |
| --- | --- | --- | --- | --- |
| `id` | `BIGINT AUTO_INCREMENT` | No | — | Clave primaria |
| `name` | `VARCHAR(120)` | No | — | Nombre del proveedor |
| `contact` | `VARCHAR(100)` | No | — | Persona de contacto; puede ser cadena vacía |
| `phone` | `VARCHAR(40)` | No | — | Teléfono; puede ser cadena vacía |
| `notes` | `VARCHAR(250)` | No | — | Observaciones; puede ser cadena vacía |

No hay `UNIQUE` sobre el nombre: pueden existir proveedores homónimos. Las columnas son `NOT NULL`, pero la aplicación normaliza los campos opcionales a `''`.

## `lots`

| Columna | Tipo | Nulo | Default | Descripción |
| --- | --- | --- | --- | --- |
| `id` | `BIGINT AUTO_INCREMENT` | No | — | Clave primaria |
| `product_id` | `BIGINT` | No | — | Producto del lote; FK a `products(id)` |
| `location_id` | `BIGINT` | No | — | Ubicación actual; FK a `locations(id)` |
| `supplier_id` | `BIGINT` | Sí | `NULL` | Proveedor; FK a `suppliers(id)` |
| `code` | `VARCHAR(60)` | No | — | Código de lote informado por el proveedor; no es único |
| `quantity` | `DECIMAL(12,3)` | No | — | Cantidad física; mayor o igual a cero |
| `unit_cost` | `DECIMAL(12,0)` | No | — | Costo unitario en CLP entero; mayor o igual a cero |
| `received_on` | `DATE` | No | — | Fecha de recepción |
| `expires_on` | `DATE` | Sí | `NULL` | Vencimiento; `NULL` significa sin vencimiento |
| `quality` | `VARCHAR(20)` | No | — | `APTO` o `RETENIDO` (`ck_lot_quality`) |

Restricciones: `PRIMARY KEY (id)`, FKs a producto, ubicación y proveedor, `CHECK (quantity >= 0 AND unit_cost >= 0)`, `CHECK (quality IN ('APTO','RETENIDO'))`.

Un mismo código de lote puede aparecer varias veces: un traslado crea una fila nueva en la ubicación destino con el mismo `code`, el mismo vencimiento y el mismo costo, y descuenta la cantidad de la fila origen. La cantidad cero se conserva para no perder la trazabilidad.

## `sales`

| Columna | Tipo | Nulo | Default | Descripción |
| --- | --- | --- | --- | --- |
| `id` | `BIGINT AUTO_INCREMENT` | No | — | Clave primaria y número visible de venta |
| `created_at` | `DATETIME(6)` | No | — | Fecha y hora de la venta en `America/Santiago` |
| `actor` | `VARCHAR(80)` | No | — | Usuario que registró la venta; texto, no FK |
| `payment_method` | `VARCHAR(20)` | No | — | `EFECTIVO`, `TARJETA` o `TRANSFERENCIA` (`ck_sale_payment_method` desde V3) |
| `total` | `DECIMAL(14,0)` | No | — | Total en CLP entero; mayor o igual a cero |
| `cancelled` | `BOOLEAN` | No | `FALSE` | Indica si la venta fue anulada |
| `cancellation_reason` | `VARCHAR(250)` | Sí | `NULL` | Motivo de la anulación |

Restricciones: `PRIMARY KEY (id)`, `CHECK (total >= 0)`, `CHECK (payment_method IN ('EFECTIVO','TARJETA','TRANSFERENCIA'))` (`ck_sale_payment_method`, agregado en V3). La anulación no borra la fila: cambia `cancelled` y guarda el motivo.

## `sale_lines`

| Columna | Tipo | Nulo | Default | Descripción |
| --- | --- | --- | --- | --- |
| `id` | `BIGINT AUTO_INCREMENT` | No | — | Clave primaria |
| `sale_id` | `BIGINT` | No | — | Venta a la que pertenece el tramo; FK a `sales(id)` |
| `lot_id` | `BIGINT` | No | — | Lote consumido; FK a `lots(id)` |
| `quantity` | `DECIMAL(12,3)` | No | — | Cantidad tomada de ese lote; mayor que cero |
| `unit_price` | `DECIMAL(12,0)` | No | — | Precio unitario al momento de la venta |
| `subtotal` | `DECIMAL(14,0)` | No | — | Subtotal del tramo; la suma de todos debe igualar `sales.total` |

Restricciones: `PRIMARY KEY (id)`, FKs a venta y lote, `CHECK (quantity > 0 AND unit_price >= 0 AND subtotal >= 0)`. Cada venta tiene al menos una línea por construcción, aunque la base no impone esa cardinalidad. El precio y el subtotal son una foto histórica: no se recalculan si después cambia `products.sale_price`.

## `movements`

| Columna | Tipo | Nulo | Default | Descripción |
| --- | --- | --- | --- | --- |
| `id` | `BIGINT AUTO_INCREMENT` | No | — | Clave primaria |
| `lot_id` | `BIGINT` | No | — | Lote afectado; FK a `lots(id)` |
| `sale_id` | `BIGINT` | Sí | `NULL` | Venta asociada, si el movimiento nace de una venta o anulación |
| `created_at` | `DATETIME(6)` | No | — | Fecha y hora del movimiento en `America/Santiago` |
| `kind` | `VARCHAR(30)` | No | — | Tipo de movimiento (`ck_movement_kind` desde V3) |
| `quantity` | `DECIMAL(12,3)` | No | — | Delta aplicado al lote; puede ser negativo, cero o positivo |
| `actor` | `VARCHAR(80)` | No | — | Usuario responsable; texto, no FK |
| `reason` | `VARCHAR(250)` | No | — | Motivo obligatorio o referencia generada |

Restricciones: `PRIMARY KEY (id)`, FKs a lote y venta, `CHECK (kind IN ('ENTRADA','VENTA','TRASLADO SALIDA','TRASLADO ENTRADA','AJUSTE','CALIDAD','ANULACIÓN'))` (`ck_movement_kind`, agregado en V3). No hay `CHECK` sobre el signo de `quantity`. Los valores que escribe el servicio son `ENTRADA`, `TRASLADO SALIDA`, `TRASLADO ENTRADA`, `AJUSTE`, `CALIDAD`, `VENTA` y `ANULACIÓN`; el significado y el signo están en la [arquitectura](ARCHITECTURE.md#7-auditoría).

No hay endpoints para modificar o borrar movimientos. Si se necesita corregir un error, se registra otro movimiento (por ejemplo, un `AJUSTE`). La suma de `quantity` de todos los movimientos de un lote coincide con `lots.quantity` si el historial empieza en la creación del lote; es una invariante de la aplicación, no una restricción de base.

## Relaciones

| Origen | Destino | Cardinalidad | Regla |
| --- | --- | --- | --- |
| `products.id` | `lots.product_id` | 1 a 0..N | Todo lote tiene producto; un producto puede no tener lotes |
| `locations.id` | `lots.location_id` | 1 a 0..N | Todo lote está en una ubicación |
| `suppliers.id` | `lots.supplier_id` | 0..1 a 0..N | El proveedor es opcional |
| `sales.id` | `sale_lines.sale_id` | 1 a 1..N | Una venta tiene al menos un tramo en la aplicación |
| `lots.id` | `sale_lines.lot_id` | 1 a 0..N | Cada tramo consume un lote |
| `lots.id` | `movements.lot_id` | 1 a 0..N | Cada movimiento pertenece a un lote |
| `sales.id` | `movements.sale_id` | 0..1 a 0..N | Solo ventas y anulaciones referencian una venta |

`app_users` no participa en relaciones: `sales.actor` y `movements.actor` son nombres de usuario desnormalizados. Esto conserva el historial aunque la cuenta se deshabilite, pero no garantiza que el usuario exista en el momento de leer el movimiento.

## Índices

| Índice | Columnas | Uso previsto |
| --- | --- | --- |
| `ix_lot_fefo` | `product_id, location_id, expires_on` | Búsqueda de lotes vendibles por producto y ubicación (V1) |
| `ix_lot_expiry` | `expires_on` | Alertas y reportes de vencimiento (V1) |
| `ix_sale_date` | `created_at` | Reportes por fecha de venta (V1) |
| `ix_movement_date` | `created_at` | Historial por fecha de movimiento (V1) |
| `ix_lot_product_expiry_received` | `product_id, expires_on, received_on` | FEFO y resumen de stock por producto (V2) |
| `ix_lot_location` | `location_id` | Bodega y traslados por ubicación (V2) |
| `ix_sale_created_desc` | `created_at DESC` | Listado de ventas más recientes primero (V2) |
| `ix_sale_line_sale` | `sale_id` | Detalle y anulación de ventas (V2) |
| `ix_movement_created_desc` | `created_at DESC` | Historial paginado de movimientos (V2) |
| `ix_movement_lot` | `lot_id` | Historial por lote y auditoría (V2) |
| `ix_product_active_name` | `active, name` | Catálogo activo ordenado por nombre (V2) |
| `ix_sale_cancelled_created` | `cancelled, created_at` | Resumen semanal y filtro por estado (V2) |
| `ix_lot_fefo_completo` | `product_id, location_id, quality, expires_on, received_on, id` | Selección FEFO completa (V3) |
| `ix_lot_quality_expiry` | `quality, expires_on` | Filtros de bodega por calidad y vencimiento (V3) |
| `ix_sale_payment_created` | `payment_method, created_at DESC` | Ventas filtradas por medio de pago (V3) |
| `ix_movement_kind_created` | `kind, created_at DESC` | Movimientos filtrados por tipo (V3) |

InnoDB crea además los índices necesarios para las claves foráneas que no tienen uno explícito. `V2__indices_y_paginacion.sql` mantiene los índices originales sin cambios (compatibilidad de checksum con bases ya migradas) y `V3__constraints_y_indices.sql` agrega solo los índices nuevos y las restricciones `CHECK`.

## Reglas que no están en la base

Estas reglas se validan en `InventoryService` o en los formularios, y una escritura directa por SQL podría violarlas. Las de `products.category`, `sales.payment_method` y `movements.kind` ya se aplican con `CHECK` desde V3 y por eso no aparecen aquí:

- `sales.total` debe ser la suma de `sale_lines.subtotal`; la base no lo verifica.
- Cada venta debe tener entre 1 y 50 líneas de entrada (antes de agrupar productos repetidos) y al menos una línea guardada.
- Las cantidades en `unidad` deben ser enteras y las de `kg` hasta tres decimales; la columna acepta tres decimales para ambas.
- Los precios y totales son enteros en CLP; la validación de monto se hace en el servicio.
- Una venta anulada no se puede anular otra vez y la reposición debe corresponder exactamente a sus líneas.
- La suma de movimientos de un lote debe cuadrar con su cantidad actual.
- No se puede archivar un producto con existencias positivas.

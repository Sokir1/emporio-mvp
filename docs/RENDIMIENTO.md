# Rendimiento de consultas, índices y paginación

Documento de la optimización aplicada a los listados de Emporio. Resume qué se
midió, qué cambió, qué índices se agregaron y cómo reproducir la evidencia.

## 1. Problema observado

Antes de esta tarea:

- `/ventas` cargaba las últimas 100 ventas, `/movimientos` los últimos 200 y la
  bodega/productos cargaban el catálogo y los lotes completos para filtrar en
  memoria.
- `InventoryQueries.stock()` recorría **todos** los lotes y todos los productos,
  agrupaba en Java y calculaba disponibles, retenidos y vencidos con `stream()`.
- Las relaciones `Lot.product`, `Lot.location`, `Lot.supplier`, `Movement.lot`
  y `Movement.sale` se resolvían con consultas adicionales al recorrer las
  filas (N+1), sobre todo en movimientos y bodega.
- El tablero cargaba todas las ventas para quedarse con los últimos 7 días.

Con 50.000 movimientos y 20.000 ventas la pantalla de movimientos seguía
trayendo cientos de filas y decenas de consultas por render.

## 2. Cambios principales

| Área | Antes | Ahora |
| --- | --- | --- |
| Ventas | `findTop100ByOrderByIdDesc()` fijo | `Page<Sale>` con `page`/`size` y filtros SQL por texto, estado, medio de pago y rango de fechas; sin parámetros usa 20 por página |
| Movimientos | `findTop200ByOrderByIdDesc()` + filtros Java | Dos fases para el listado sin filtros: IDs de la página (sin joins) + filas de esa página con `@EntityGraph`; con filtros (texto, tipo, fechas, producto) una consulta paginada en SQL |
| Productos | `findAll()` de productos y lotes + agrupación Java | `Page<Product>` filtrada en SQL y una consulta agregada por página para el stock |
| Bodega | `findAllByOrderByIdDesc()` + filtro Java | `Page<Lot>` con filtros SQL y `@EntityGraph(product, location)` |
| Alertas de vencimiento | cargaba todos los lotes positivos y filtraba | `findExpiring(limit)` con `quantity > 0` y `expires_on <= :limit` |
| Valor de inventario | recorría todos los lotes | `sum(quantity * unit_cost)` en una consulta |
| Tablero semanal | cargaba todas las ventas | ventana de 7 días, solo no anuladas |
| Reporte ejecutivo (ventas) | ventas desde `desde` y una consulta de líneas por venta (N+1); `hasta` filtrado en memoria | ventas del período en SQL (`hasta` inclusivo por día) y una consulta batch de líneas con lote y producto: **2 consultas como máximo** |
| Conciliación (reporte ejecutivo y API) | cargaba todos los movimientos y todos los lotes en memoria, con asociaciones EAGER | una consulta agregada por lote (`left join` + `group by`) compartida por el reporte y `GET /api/v1/reconciliation`: **1 consulta**, sin materializar el historial |

Las plantillas de listado reciben `rows`, `sales`, `movements`, `lots` y el
atributo `pagina` con el contrato de la sección 4; además incorporan controles
accesibles de página y conservan los filtros activos en los enlaces.

## 3. Restricciones e índices agregados (`V2` y `V3`)

La migración es aditiva y compatible con bases ya migradas: `V2__indices_y_paginacion.sql`
conserva los índices originales sin cambios (así una instalación existente no
detecta un checksum distinto) y `V3__constraints_y_indices.sql` agrega solo los
`CHECK` y los índices nuevos. Los índices usan `CREATE INDEX IF NOT EXISTS`
(soportado por MariaDB 11.4 y H2 2.x) y los `CHECK` se aplican una sola vez
porque Flyway versiona la migración. Los comentarios de cada objeto están en el
SQL.

| Índice | Columnas | Consulta que acelera |
| --- | --- | --- |
| `ix_lot_product_expiry_received` | `lots(product_id, expires_on, received_on)` | FEFO y resumen de stock por producto: `where product_id = ? group by product_id`, orden por vencimiento/recepción |
| `ix_lot_location` | `lots(location_id)` | Bodega y traslados: `where location_id = ? and quantity > 0` |
| `ix_sale_created_desc` | `sales(created_at DESC)` | Orden explícito `orden=fecha` y consultas por rango de fecha |
| `ix_sale_line_sale` | `sale_lines(sale_id)` | Detalle/anulación: `where sale_id = ?` |
| `ix_movement_created_desc` | `movements(created_at DESC)` | Orden explícito `orden=fecha` y reportes por fecha |
| `ix_movement_lot` | `movements(lot_id)` | Historial por producto/lote: `where lot_id = ?` |
| `ix_product_active_name` | `products(active, name)` | Catálogo activo ordenado por nombre |
| `ix_sale_cancelled_created` | `sales(cancelled, created_at)` | Resumen semanal que excluye anuladas y filtro por estado |
| `ix_lot_fefo_completo` | `lots(product_id, location_id, quality, expires_on, received_on, id)` | Selección FEFO completa: producto, ubicación y calidad, ordenada por vencimiento y recepción |
| `ix_lot_quality_expiry` | `lots(quality, expires_on)` | Filtros de bodega por calidad y vencimiento |
| `ix_sale_payment_created` | `sales(payment_method, created_at DESC)` | Historial de ventas filtrado por medio de pago |
| `ix_movement_kind_created` | `movements(kind, created_at DESC)` | Historial filtrado por tipo de movimiento |

Los ocho índices de V2 siguen sin cambios; los cuatro últimos y los `CHECK` que
faltaban para `products.category`, `sales.payment_method` y `movements.kind`
los agrega V3; las reglas numéricas y de dominio restantes ya existían en V1.
`SqlConstraintsTest` aplica los tres archivos con Flyway sobre H2 en modo
MariaDB y comprueba los rechazos y el orden de columnas de los índices.

Verificación automatizada: `SqlConstraintsTest` aplica V1, V2 y V3 con Flyway
sobre **H2 2.3** en modo MariaDB, comprueba que los `CHECK` rechacen datos
inválidos y consulta `information_schema.index_columns` para validar el orden
de columnas del índice FEFO y de los índices de historial. `MariaDbSmokeIT`
conserva la verificación contra MariaDB real (Testcontainers) cuando se ejecuta
con la etiqueta `mariadb-it`.

## 4. Paginación

`InventoryQueries.Pagina<T>` es un `record` con:

- `items`, `page` (1-based), `size`, `total`, `totalPages`;
- helpers `hayAnterior()`, `haySiguiente()`, `desde()`, `hasta()`.

Métodos nuevos:

```java
Pagina<Sale>      ventas(int page, int size, String search, String status, String payment,
                         LocalDate desde, LocalDate hasta, String orden)
Pagina<Movement>  movimientos(int page, int size, String search, String kind,
                              LocalDate desde, LocalDate hasta, String orden)
Pagina<Movement>  historialProducto(int page, int size, Long productId, String search,
                                    String kind, LocalDate desde, LocalDate hasta, String orden)
Pagina<StockRow>  productos(int page, int size, String search, String category, String status, String orden)
Pagina<Lot>       lotes(int page, int size, Long locationId, String search,
                        String quality, String expiry, String orden)
```

Reglas:

- `page` se normaliza a **1..N**; `size` se limita a **1..100**. Si `size` es
  inválido se usa 20.
- El orden se resuelve con listas blancas; un valor desconocido cae al orden
  por defecto:
  - ventas: `recientes` (id DESC), `antiguas`, `fecha`, `total`;
  - movimientos: `recientes` (id DESC), `antiguos`, `fecha`, `tipo`;
  - productos: `nombre`, `precio`, `categoria`, `minimo`;
  - bodega: `reciente` (id DESC), `vencimiento`, `cantidad`.
- **Siempre paginado**: sin `page`/`size` se usa la página 1 con 20 filas. Una
  página pedida más allá del final se sirve como la última página real.
- **Filtros**: ventas (`q`, `status`, `payment`, `desde`, `hasta`), movimientos
  (`q`, `kind`, `desde`, `hasta`), productos (`q`, `category`, `status`),
  bodega (`q`, `locationId`, `quality`, `expiry`) e historial de producto
  (`q`, `kind`, `desde`, `hasta`). El rango de fechas es inclusivo por día.

Ejemplos:

```text
/ventas?page=1&size=20&status=REGISTRADA&desde=2026-01-01&hasta=2026-01-31
/movimientos?page=2&size=25&q=queso&kind=VENTA&orden=fecha
/productos?page=1&size=20&category=Quesos&status=BAJO
/bodega?page=1&size=20&locationId=2&quality=APTO&expiry=POR_VENCER
/productos/7?page=1&size=20&kind=VENTA
```

## 5. N+1 y conteo de consultas

Medición con `verification/src/test/java/cl/emporio/RendimientoTest.java`
(`spring.jpa.properties.hibernate.generate_statistics=true`). Datos: 20
productos (18 activos), 60 lotes, 150 ventas y 300 movimientos en H2. Se cuenta
`prepareStatementCount` por render; las cifras incluyen la consulta de
`WebAdvice` para el nombre del usuario (1 por página).

| Pantalla | Consultas antes | Consultas después | Mejora |
| --- | ---: | ---: | ---: |
| `/ventas` | 2 | 2 | ya estaba acotada; ahora acepta páginas |
| `/movimientos` | **62** | **2** | −97 % |
| `/productos` | **25** | **4** | −84 % |
| `/bodega` | **25** | **3** | −88 % |

El N+1 se eliminó con:

- `@EntityGraph` en `MovementRepository` (`lot`, `lot.product`, `lot.location`,
  `sale`) y en la consulta paginada;
- `@EntityGraph` en `LotRepository` (`product`, `location`, `supplier`);
- `@EntityGraph` en `SaleLineRepository` (`lot`, `lot.product`);
- dos fases para movimientos sin filtros: primero `select m.id` con el orden y
  el `limit`, después `select m ... where m.id in (...)` con las asociaciones.
  Así MariaDB no ordena las 50.000 filas para devolver 20.

### Medición con la aplicación real (MariaDB + 50.000 movimientos)

Aplicación levantada contra MariaDB 11.4 con Flyway, `ADMIN_PASSWORD` de
prueba y `hibernate.generate_statistics=true`. Datos: 200 productos, 600 lotes,
20.000 ventas y 50.000 movimientos. Tiempos de `curl` local (10 ejecuciones,
incluyen estadísticas de Hibernate y el proceso `curl`):

| URL | SQL por request | mín | mediana | máx |
| --- | ---: | ---: | ---: | ---: |
| `/ventas?page=1&size=20` | 3 | 58 ms | **82 ms** | 150 ms |
| `/movimientos?page=1&size=20` | 4 | 90 ms | **153 ms** | 285 ms |
| `/productos?page=1&size=20` | 5 | 69 ms | 104 ms | 141 ms |
| `/bodega?page=1&size=20` | 4 | 81 ms | 98 ms | 144 ms |

Las 3-5 consultas se explican por: conteo de página, consulta de la página,
consulta de usuario de `WebAdvice` y, en productos, los dos agregados de stock
(una consulta para totales y otra para ubicaciones). No hay una consulta por
fila.

## 6. Reproducir la medición

Wrapper (cuando está versionado en el repo):

```powershell
.\mvnw.cmd -B -ntp -f verification/pom.xml test
```

Si tu copia no tiene `mvnw.cmd`, usá el Maven instalado con los mismos
argumentos:

```powershell
mvn -B -ntp -f verification/pom.xml test
```

El test imprime las líneas:

```text
PERF|/ventas|consultas=2|ms=...
PERF|/movimientos|consultas=2|ms=...
PERF|/productos|consultas=4|ms=...
PERF|/bodega|consultas=3|ms=...
PERF|resumenVentas|consultas=2|ventas=42
PERF|conciliar|consultas=1|lotes=50|movimientos=10200
```

`RendimientoTest#resumenVentasRespetaHastaYNoHaceN1` comprueba ese último valor:
una venta de un día vecino no entra al resumen y el margen por producto sigue
saliendo del costo del lote original.

`RendimientoTest#conciliacionUsaUnaConsultaAgregada` mide la conciliación con 200
y 10.200 movimientos: el conteo se mantiene en **1 consulta** y la misma consulta
agregada reporta el descuadre con su detalle y su cantidad de movimientos.

Para contar SQL en la aplicación real:

```powershell
java -jar Backend/target/emporio-3.0.0.jar `
  --spring.jpa.properties.hibernate.generate_statistics=true `
  --logging.level.org.hibernate.engine.internal.StatisticalLoggingSessionEventListener=INFO
```

Cada request deja un bloque `Session Metrics` con `preparing N JDBC statements`;
la suma de los bloques de una página es el conteo reportado arriba.

### MariaDB 11.4 + Flyway

```powershell
docker run -d --name emporio-perf-db `
  -e MARIADB_ROOT_PASSWORD=clave-root `
  -e MARIADB_DATABASE=emporio_test `
  -e MARIADB_USER=emporio_test `
  -e MARIADB_PASSWORD=clave-test `
  -p 127.0.0.1:3308:3306 mariadb:11.4

$env:TEST_DB_URL = 'jdbc:mariadb://127.0.0.1:3308/emporio_test'
$env:TEST_DB_USER = 'emporio_test'
$env:TEST_DB_PASSWORD = 'clave-test'
mvn -B -ntp -f verification/pom.xml test -Dtest.profile=maria-test
```

En esta corrida Flyway aplicó V1, V2 y V3 y el esquema validó con
`spring.jpa.hibernate.ddl-auto=validate`.

## 7. Límites y compatibilidad

- No se modificó `InventoryService` ni sus firmas. Las consultas nuevas viven
  en `InventoryQueries`/repositorios.
- Las plantillas de listado incorporan los controles de página y filtros; no se
  modificaron los `poms` ni `.github`.
- H2 usa `ddl-auto=create-drop` en el perfil de tests; la migración V2 se
  verifica contra MariaDB real y su sintaxis se ejecutó también sobre H2.
- Las consultas usan solo SQL/JPQL compatible con MariaDB 11.4 y H2: `case`,
  `sum`, `count`, `group by`, `coalesce`, `lower`, `like ... escape '!'`, sin
  `group_concat` ni funciones exclusivas.
- La lectura sin paginar se conserva únicamente en `queries.stock()` para el
  CSV y las métricas del tablero; los listados ya no cargan el historial completo.

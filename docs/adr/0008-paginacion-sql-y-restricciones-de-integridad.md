# 0008 · Paginación SQL y restricciones de integridad

- **Estado:** aceptado
- **Fecha:** 2026-11-29
- **Decisores:** equipo de Emporio
- **Ámbito:** consultas de listado, esquema y migraciones

## Contexto y problema

Los listados de productos, bodega, ventas y movimientos nacieron para un negocio pequeño y usaban dos atajos: límites fijos (`findTop100ByOrderByIdDesc` en ventas, `findTop200ByOrderByIdDesc` en movimientos) y filtros u orden en memoria mediante `findAll` y `stream`. A medida que crece el historial esos límites truncan resultados sin avisar —una venta antigua desaparece del listado— y cargar todos los productos y lotes para calcular stock consume memoria y latencia. La pantalla de movimientos llegó a unas 62 consultas por render por N+1 (ver `docs/RENDIMIENTO.md`).

Al mismo tiempo, varias reglas de dominio solo viven en Java: `sales.payment_method`, `movements.kind` y `products.category` se validan en `InventoryService`, pero no en la base. Una escritura manual o un bug de una ruta nueva puede dejar datos que el modelo no acepta. Los índices de `V1` (`ix_lot_fefo`) no cubren la consulta FEFO real (producto + ubicación + calidad + vencimiento + recepción) ni los filtros paginados.

El problema es paginar y filtrar en SQL sin romper las plantillas ni el contrato actual, y endurecer el esquema con restricciones e índices en una migración aditiva, reproducible en MariaDB 11.4 y H2 2.x.

## Opciones consideradas

1. **Mantener límites fijos y filtros en memoria.** Simple y ya funciona, pero oculta datos y no escala; el límite se vuelve un bug de negocio cuando el historial supera el tope.
2. **`Pageable`/`Page` de Spring Data con consultas JPQL y listas blancas de orden.** Devuelve página, total y total de páginas; el filtro viaja en SQL; encaja con Spring MVC y Thymeleaf. Requiere contar y cuidar el N+1.
3. **Paginación por cursor/keyset.** Más eficiente en páginas profundas, pero exige un cursor opaco, cambiar enlaces y plantillas, y no da total de páginas.
4. **SQL manual con `JdbcTemplate` y `LIMIT`/`OFFSET`.** Control total, pero pierde repositorios, `@EntityGraph` y el mapeo de entidades; más código para el mismo resultado.
5. **Solo restricciones en Java.** No protege escrituras externas ni restaura la confianza en el esquema; una migración con `CHECK` es más barata y falla temprano.

## Factores de decisión

- No truncar datos sin avisar; el usuario debe poder navegar todo el historial.
- Latencia y memoria acotadas por página, no por tamaño del histórico.
- Filtros y orden en la base, con orden determinista y listas blancas para no aceptar un campo `sort` arbitrario.
- Compatibilidad con las plantillas y los enlaces existentes; el cambio se puede desplegar sin reescribir la interfaz.
- Migración aditiva, idempotente y aplicable sobre datos existentes sin perderlos.
- Pruebas reales de la migración y de las consultas; H2 para rapidez, MariaDB para la verdad.

## Pros y contras de las opciones

| Opción | Ventajas | Costos |
| --- | --- | --- |
| Límites fijos | Cero cambios | Truncamiento silencioso y memoria creciente |
| `Pageable` + JPQL | Estándar, total y páginas, filtros SQL | Conteo y riesgo de N+1 si no se resuelve |
| Keyset | Muy eficiente en profundidad | Sin total, cursor y cambios de interfaz |
| SQL manual | Control fino | Pierde repositorios y el mapeo de entidades |
| Solo Java | Sin migración | No protege escrituras externas |

## Decisión

Se adopta **paginación SQL con Spring Data** en productos, bodega, ventas y movimientos. Los repositorios exponen `Page<T>` y `Pageable`; `InventoryQueries.Pagina<T>` normaliza el resultado a un `record` con `items`, `page` (1-based), `size`, `total` y `totalPages`, y helpers `hayAnterior`, `haySiguiente`, `desde` y `hasta`. `page` se normaliza a 1..N y `size` a 1..100 (20 por defecto). El orden se resuelve con listas blancas en `InventoryQueries` (`recientes`, `antiguas`, `fecha`, `total`, `tipo`, `vencimiento`, `cantidad`, `nombre`, `precio`, `categoria`, `minimo`) y nunca se acepta un campo de orden arbitrario del cliente.

Los filtros se aplican en SQL: búsqueda por nombre, SKU o ubicación con `like ... escape '!'`, estado de stock con subconsultas agregadas, categoría, ubicación, tipo, medio de pago, fechas y número de venta. En movimientos sin filtros se usan **dos fases**: primero los IDs de la página con `select m.id` y el límite, después las filas de esa página con `@EntityGraph` para lote, producto, ubicación y venta. En productos, el stock de la página se calcula con una consulta agregada (`resumenPorProductos`) y no recorriendo todos los lotes. Se eliminan `findTop100ByOrderByIdDesc` y `findTop200ByOrderByIdDesc` de los listados; sin `page` ni `size` se sirve la primera página de 20 elementos, y la exportación CSV y los reportes mantienen su propio camino completo.

La migración `V2__constraints_y_indices.sql` es **aditiva** y no edita `V1`. Agrega `CHECK` para `products.category` (`ck_product_category`), `sales.payment_method` (`ck_sale_payment_method`) y `movements.kind` (`ck_movement_kind`), con los mismos valores que valida el servicio. Agrega índices compuestos: `ix_lot_fefo_completo (product_id, location_id, quality, expires_on, received_on, id)`, `ix_lot_quality_expiry`, `ix_lot_product_expiry_received`, `ix_lot_location`, `ix_sale_created_desc`, `ix_sale_cancelled_created`, `ix_sale_payment_created`, `ix_sale_line_sale`, `ix_movement_created_desc`, `ix_movement_kind_created`, `ix_movement_lot` e `ix_product_active_name`. Usa `CREATE INDEX IF NOT EXISTS`, soportado por MariaDB 11.4 y H2 2.x; Flyway versiona la migración y una segunda ejecución no la repite.

Antes de desplegar `V2` sobre una base con datos se ejecuta la consulta de prevalidación de valores fuera de dominio. Si hay filas inválidas, Flyway falla y la aplicación no arranca: es el comportamiento buscado, porque el esquema no debe aceptar datos que el dominio rechaza. La corrección se hace con un script revisado y respaldo previo, no con un `UPDATE` a ciegas.

## Consecuencias

- **Positivas:** el historial completo es navegable y no se trunca; memoria y latencia por request quedan acotadas; filtros y orden se resuelven en la base; el N+1 de movimientos, productos y bodega baja a 2-5 consultas por render según la pantalla; las reglas críticas quedan también en el esquema; los índices FEFO coinciden con la consulta real; la migración es aditiva y probada con Flyway.
- **Negativas:** cada página ejecuta un `count(*)` adicional; las páginas profundas con `OFFSET` siguen costando más; los `CHECK` pueden rechazar datos históricos inválidos y obligan a una ventana de mantenimiento; H2 no es MariaDB y la sintaxis se debe probar en ambos; los índices agregan escritura y espacio; el camino sin paginar conserva los topes anteriores y puede convivir con la nueva interfaz.
- **Seguimiento:** medir páginas profundas y evaluar keyset si el historial crece mucho; mantener las listas blancas de orden; no reintroducir `findTop` en listados; agregar `V3` para cualquier restricción nueva; repetir la prueba contra MariaDB real antes de cada release. No editar `V2` una vez aplicada (ADR 0004).

## Notas de implementación

- `PageRequest.of(page - 1, size, sort)` con `size` acotado; el `Sort` se construye solo desde la lista blanca.
- `@EntityGraph` en movimientos, lotes y líneas de venta para evitar N+1; las ventas no tienen asociaciones que cargar.
- El conteo de `Page` usa el mismo filtro; si el conteo es caro, revisar índices antes de agregar caché.
- `V2` se prueba con Flyway sobre H2 en modo MariaDB (`SqlConstraintsTest`) y con MariaDB 11.4; la aplicación usa `ddl-auto=validate`.
- La `V2` definitiva reemplaza a la `V2` provisional de índices ya presente en el repositorio. Ese reemplazo es seguro solo si la provisional no se aplicó en ninguna instalación; si ya se aplicó, Flyway valida checksum y versión, y la migración de restricciones debe publicarse como `V3` sin tocar la `V2` existente (ADR 0004).
- La compatibilidad sin parámetros se resuelve con `page=1` y `size=20`; los enlaces viejos siguen abriendo la primera página y la interfaz navega con `page` y `size`.
- La consulta FEFO de `InventoryService` todavía ordena en memoria después de cargar los lotes del producto; el índice compuesto queda preparado para mover ese orden a SQL en una tarea posterior.

## Referencias

- `Backend/src/main/resources/db/migration/V2__constraints_y_indices.sql`.
- `Backend/src/main/java/cl/emporio/service/InventoryQueries.java`.
- `Backend/src/main/java/cl/emporio/repository/ProductRepository.java`, `LotRepository.java`, `SaleRepository.java` y `MovementRepository.java`.
- `verification/src/test/java/cl/emporio/PaginationQueryTest.java`, `SqlConstraintsTest.java` y `web/PaginationWebTest.java`.
- `docs/RENDIMIENTO.md` y `docs/MODELO-DE-DATOS.md`.
- ADR 0003 (FEFO) y ADR 0004 (Flyway).

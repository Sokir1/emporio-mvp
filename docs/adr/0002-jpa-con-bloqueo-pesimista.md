# 0002 · JPA con bloqueo pesimista por producto

- **Estado:** aceptado
- **Fecha:** 2026-11-28
- **Decisores:** equipo de Emporio
- **Ámbito:** persistencia y concurrencia de stock

## Contexto y problema

El stock se descuenta en ventas, recepciones, traslados, ajustes y anulaciones. Dos personas pueden vender el mismo producto al mismo tiempo, desde dos pestañas o dos equipos, y el sistema no puede dejar cantidades negativas ni vender la misma última unidad dos veces. La base es MariaDB y la aplicación usa Spring Data JPA con Hibernate.

El problema es cómo coordinar transacciones que leen y escriben los mismos lotes. Una validación en memoria del proceso no alcanza si en el futuro hay más de una instancia de la aplicación; además, el código ya está organizado alrededor de la entidad `Product` como agregado de stock, aunque las cantidades vivan en `Lot`.

## Opciones consideradas

1. **Bloqueo optimista con `@Version` y reintentos.** Cada fila lleva una versión; si dos transacciones modifican la misma fila, una falla y se reintenta. Requiere manejar el conflicto en la capa web y repetir la operación completa, con riesgo de efectos laterales.
2. **Bloqueo pesimista sobre `Product`.** La transacción bloquea la fila del producto con `SELECT ... FOR UPDATE`; las demás esperan y luego leen el stock confirmado. Es simple de razonar y la base impone la exclusión.
3. **Nivel de aislamiento `SERIALIZABLE`.** Serializa más de lo necesario y puede producir más conflictos y errores de deadlock, sin una ganancia clara para este dominio.
4. **`synchronized` en la JVM.** Solo funciona con una instancia y no protege si hay dos procesos; no es una solución de persistencia.

## Factores de decisión

- La invariante “stock nunca negativo” no puede depender de la suerte del interleaving.
- Debe funcionar con más de una instancia de la aplicación y con la base como árbitro.
- La operación debe ser fácil de explicar, probar y depurar.
- Una venta puede tocar varios productos y debe evitar deadlocks.
- El rendimiento importa, pero el negocio es pequeño y la corrección pesa más.

## Pros y contras de las opciones

| Opción | Ventajas | Costos |
| --- | --- | --- |
| Lock pesimista por producto | Correcto por base, simple, multi-instancia | Bloqueo grueso, esperas y sin reintento |
| Optimista con `@Version` | Menos esperas y buena concurrencia | Reintentos de la operación completa |
| `SERIALIZABLE` | Exclusión amplia | Más conflictos y deadlocks, sin ventaja clara |
| `synchronized` en JVM | Trivial de escribir | Solo una instancia, no protege la base |

## Decisión

Se usa **bloqueo pesimista de escritura sobre `Product`**, mediante `@Lock(LockModeType.PESSIMISTIC_WRITE)` en `ProductRepository.lockById`. Hibernate emite `SELECT ... FOR UPDATE`, MariaDB mantiene el bloqueo hasta el commit o rollback, y la transacción se ejecuta con aislamiento `READ_COMMITTED`.

Todas las operaciones que modifican stock pasan por `InventoryService.lockProduct` antes de leer o escribir lotes: recepción, traslado, ajuste, calidad, venta y anulación. En una venta con varios productos, los ids se acumulan en un `TreeMap` y se bloquean en orden ascendente; la anulación bloquea la venta y después los productos de sus líneas, también ordenados. Este orden total evita la espera circular entre dos transacciones que necesitan los mismos productos en distinto orden.

No se agrega `@Version` ni una política de reintentos. El conflicto se resuelve esperando el lock; si el stock ya no alcanza, la operación falla con `BusinessException` y se revierte completa.

## Consecuencias

- **Positivas:** la invariante “no vender más de lo disponible” se cumple sin lógica distribuida; funciona aunque haya más de una instancia; el flujo es fácil de explicar y de probar; no hay reintentos que dupliquen efectos.
- **Negativas:** el bloqueo es grueso: dos ventas del mismo producto en ubicaciones distintas se serializan; una transacción larga hace esperar a las demás; no hay timeout de lock configurado ni reintento automático; el rendimiento se degrada si la contención crece.
- **Seguimiento:** medir la contención antes de cambiar el diseño. Si aparece, evaluar locks por lote o una combinación de versión optimista con reintento acotado. Cualquier cambio debe conservar el orden de adquisición y las pruebas de concurrencia.

## Notas de implementación

- El lock se toma sobre `Product`, no sobre `Lot`; los lotes se leen después y se ordenan por FEFO.
- `em.refresh(producto)` descarta el estado cacheado antes de decidir.
- La prueba de concurrencia usa dos hilos y exige una sola venta exitosa; la prueba de integración con MariaDB debe confirmar el `FOR UPDATE` real.
- Cualquier consulta nueva que escriba stock debe entrar por `lockProduct`, no por un repositorio directo.

## Referencias

- `Backend/src/main/java/cl/emporio/repository/ProductRepository.java` (`lockById`).
- `Backend/src/main/java/cl/emporio/service/InventoryService.java` (`sell`, `cancelSale`, `lockProduct`, `lockedLot`).
- `Backend/src/main/resources/application.properties` (`transaction-isolation=READ_COMMITTED`).
- `verification/src/test/java/cl/emporio/InventoryTest.java` (`simultaneousSalesCannotOversell`).
- `docs/ARCHITECTURE.md`, sección 6.

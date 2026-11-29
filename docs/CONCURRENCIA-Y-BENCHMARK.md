# Concurrencia, orden de bloqueo y benchmark de estrés

Documento de la prueba de estrés concurrente de Emporio. Explica por qué el
código no puede dejar stock negativo ni interbloquearse al vender, anular,
recibir o trasladar, y registra las mediciones reales de la corrida. Todo lo
descrito aquí está implementado en
`verification/src/test/java/cl/emporio/StressConcurrencyTest.java`; no se
modificó ninguna clase de producción.

## 1. Qué se prueba y por qué

Los tests de concurrencia anteriores (`ConcurrencyTest`) usan Mockito: verifican
que `InventoryService` pide los bloqueos en el orden correcto, pero no ejecutan
transacciones reales. `StressConcurrencyTest` ejecuta el bean transaccional
contra una base H2 en memoria con hilos reales, de modo que cada operación abre
su propia transacción y su propia conexión:

```text
hilo 1 ──> proxy @Transactional de InventoryService ──> H2 (conexión 1)
hilo 2 ──> proxy @Transactional de InventoryService ──> H2 (conexión 2)
...
```

Tres escenarios, ejecutados en secuencia:

| Test | Hilos | Operaciones concurrentes |
| --- | ---: | --- |
| `multiProductOppositeOrderHasNoDeadlockAndConservesStock` | **14** | 14 ventas de 1 kg de dos productos, la mitad en orden `[A, B]` y la otra mitad en orden `[B, A]`, sobre productos con 3 lotes cada uno |
| `concurrentDoubleCancellationRestoresStockOnce` | **12** | 12 anulaciones simultáneas de la **misma** venta (una venta de 3 kg repartida en 2 lotes) |
| `concurrentReceiveSellTransferConservesAuditInvariant` | **20** | 6 recepciones, 8 ventas y 6 traslados simultáneos del mismo producto entre Sala y Resguardo |

Cada hilo espera en un `CountDownLatch` de arranque y todos salen a la vez. El
test principal recoge los `Future` con un límite global de 40 s: un deadlock se
manifiesta como `TimeoutException` y hace fallar la prueba, nunca cuelga la
suite.

La prueba se anota con `@Transactional(propagation = NOT_SUPPORTED)` porque la
base de tests (`DomainTestSupport`, `@Transactional`) envuelve cada test en una
transacción de JUnit. Esa transacción no se propagaría a los hilos y, además,
las lecturas finales verían datos no confirmados. Sin transacción de prueba,
cada llamada al servicio confirma de verdad y las verificaciones posteriores
leen el estado real de la base.

## 2. Bloqueo pesimista y orden total de adquisición

Todas las escrituras de stock pasan por el mismo punto:

```java
// ProductRepository
@Lock(LockModeType.PESSIMISTIC_WRITE)
@Query("select p from Product p where p.id = :id")
Optional<Product> lockById(Long id);
```

`PESSIMISTIC_WRITE` se traduce en un `SELECT ... FOR UPDATE` sobre la fila del
producto. El bloqueo dura hasta el `commit`/`rollback` de la transacción de la
operación. Como `lockProduct` se usa en `receive`, `transfer`, `adjust`,
`quality`, `sell` y `cancelSale`, dos operaciones sobre el mismo producto se
serializan aunque lleguen por caminos distintos.

### 2.1 `sell`: un bloqueo por producto y en orden ascendente de id

```java
SortedMap<Long, BigDecimal> requested = new TreeMap<>();
for (SaleItem item : items) {
    requested.merge(item.productId(), item.quantity(), BigDecimal::add);
}
Map<Long, Product> locked = new LinkedHashMap<>();
requested.keySet().forEach(id -> locked.put(id, lockProduct(id)));
```

Dos propiedades importantes:

1. **`merge` por id**: si el carrito repite un producto en varias líneas, queda
   una sola entrada. Se bloquea una única vez, no dos.
2. **`TreeMap`**: los productos se bloquean siempre de menor a mayor id,
   independientemente del orden en que el usuario agregó los productos a la
   venta. El test envía `[A, B]` y `[B, A]` justamente para comprobarlo.

Este orden ascendente es un **orden total** sobre los productos. Dos ventas que
compartan uno o más productos adquieren sus bloqueos en la misma dirección, así
que no puede formarse el ciclo clásico `A→B` / `B→A`. Si una venta futura
rompiera el `TreeMap` y bloqueara en el orden del carrito, el escenario de 14
hilos con órdenes opuestos lo detectaría: H2 responde con deadlock o timeout de
bloqueo y el test falla.

### 2.2 `cancelSale`: primero la venta, después los productos ascendentes

Orden de bloqueo de una anulación:

```text
fila de Sale  ──>  filas de Product en orden ascendente de id  ──>  lotes
```

En código:

```java
Sale sale = sales.lockById(id) ...;          // SELECT ... FOR UPDATE sobre sales
if (sale.cancelled) throw new BusinessException("Esta venta ya está anulada.");
List<SaleLine> saleLines = lines.findBySaleIdOrderByIdAsc(id);
saleLines.stream().map(l -> l.lot.product.id).distinct().sorted()
         .forEach(this::lockProduct);         // productos: distinct + sorted
for (SaleLine line : saleLines) {
    em.refresh(line.lot);                     // cantidad confirmada por otras tx
    line.lot.quantity = line.lot.quantity.add(line.quantity);
    audit(line.lot, "ANULACIÓN", line.quantity, actor, reason, sale);
    em.flush();                               // varias líneas pueden ser del mismo lote
}
sale.cancelled = true;
sale.cancellationReason = reason;
```

Por qué no hay deadlock:

- Una venta (`sell`) bloquea **solo productos** y en orden ascendente; la venta
  nueva se inserta, no se bloquea una fila de `Sale` existente. Una anulación
  bloquea primero una fila de `Sale` distinta y después productos ascendentes.
  No existe camino en el que una venta espere una fila de `Sale` que tenga una
  anulación mientras esta espera un producto que tenga la venta.
- Dos anulaciones de ventas distintas que comparten productos: cada una bloquea
  su propia fila de `Sale` y luego los productos en el mismo orden ascendente.
- Dos anulaciones de la **misma** venta: la segunda espera la fila de `Sale`; al
  obtenerla ve `cancelled == true` y lanza `BusinessException` antes de tocar
  ningún lote.

Por qué restituye exactamente una vez:

- La comprobación `sale.cancelled` ocurre **después** de adquirir el bloqueo
  pesimista de la venta. No es una lectura sucia ni un "check-then-act" sin
  protección: la transacción ganadora mantiene la fila bloqueada hasta el
  `commit`, y las demás releen el valor confirmado al obtener el bloqueo.
- La restitución de cantidades, la creación de movimientos `ANULACIÓN`, el
  cambio de `cancelled` y del motivo están en la misma transacción. Un error a
  mitad de camino revierte todo; no quedan restituciones parciales.
- `em.refresh(line.lot)` + `em.flush()` aseguran que, si una venta tiene dos
  tramos del mismo lote, el segundo tramo suma sobre la cantidad ya actualizada.

## 3. Invariante de conservación de la auditoría

Cada mutación de `Lot.quantity` escribe exactamente un `Movement` con el signo
del efecto:

| Tipo de movimiento | Signo / cantidad | Efecto sobre el lote |
| --- | --- | --- |
| `ENTRADA` | `+q` | recepción de un lote nuevo |
| `VENTA` | `-q` | consumo FEFO de un tramo |
| `ANULACIÓN` | `+q` | restitución de un tramo anulado |
| `TRASLADO SALIDA` | `-q` | lote origen del traslado |
| `TRASLADO ENTRADA` | `+q` | lote destino del traslado |
| `AJUSTE` | `delta` (puede ser negativo) | conteo físico o merma |
| `CALIDAD` | `0` | cambio de estado, no altera cantidad |

Entonces, para todo lote creado a través de `InventoryService`:

```text
sum(movements.quantity where movements.lot_id = lot.id) == lot.quantity
```

La suma arranca en 0 y cada operación suma exactamente el mismo delta que aplica
al lote. Los traslados crean el lote destino y le escriben su `TRASLADO ENTRADA`,
por lo que también cumplen la invariante. Esta es la propiedad que verifica el
test para **cada lote** de los escenarios, además de las sumas por producto.

No se aplica a lotes insertados directamente con repositorios (por ejemplo, los
datos de siembra de `RendimientoTest`): esos lotes no pasaron por la auditoría
del servicio. `StressConcurrencyTest` crea todo su stock con `receive`/`sell`/
`transfer`, así que la invariante debe cumplirse sin excepciones.

## 4. Escenarios y resultados esperados

Los datos se crean a través de `Factory` (recepción real) antes de lanzar los
hilos. Los conteos son deterministas porque en estos escenarios **todas** las
operaciones deben terminar bien; los tiempos son los únicos valores variables.

### 4.1 Ventas cruzadas (`multiProductOppositeOrderHasNoDeadlockAndConservesStock`)

- Productos `CROSS-A` y `CROSS-B`, 3 lotes de 10 kg cada uno en la Sala de venta.
- 14 hilos: 7 venden `[A, B]`, 7 venden `[B, A]`; cada uno vende 1 kg de cada
  producto.
- Resultado: 14 ventas exitosas, 0 timeouts, 0 errores.
- Stock: inicial 60 kg; vendido 28 kg; restante 32 kg (16 por producto). Se
  cumple `initialTotal == soldTotal + remainingTotal`.
- Auditoría: 34 movimientos (6 `ENTRADA` de recepción + 28 `VENTA`); para cada
  uno de los 6 lotes, `sum(movements.quantity) == lot.quantity`.

### 4.2 Anulación concurrente (`concurrentDoubleCancellationRestoresStockOnce`)

- Producto `CANCEL-C`, 3 lotes de 2 kg; una venta de 3 kg que se reparte en dos
  tramos (2 kg del primer lote y 1 kg del segundo).
- 12 hilos intentan `cancelSale` a la vez.
- Resultado: **1** anulación exitosa y **11** `BusinessException` con el mensaje
  "Esta venta ya está anulada".
- Stock: vuelve a 6 kg; cada lote vuelve a 2 kg. No hay restitución doble.
- Auditoría: 2 movimientos `ANULACIÓN` (uno por tramo) que suman 3 kg; el total
  de movimientos del producto suma 6 kg, igual al stock final.

### 4.3 Recepciones, ventas y traslados mezclados (`concurrentReceiveSellTransferConservesAuditInvariant`)

- Producto `MIX-D` con 20 kg en Sala y 20 kg en Resguardo.
- 20 hilos: 6 recepciones de 5 kg (3 en Sala y 3 en Resguardo), 8 ventas de 1 kg
  desde Sala y 6 traslados de 1 kg desde el lote inicial de Sala hacia
  Resguardo. Todas las operaciones tocan el mismo producto y, por lo tanto, el
  mismo bloqueo pesimista.
- Resultado: 20 operaciones exitosas, 0 timeouts, 0 errores.
- Stock: inicial 40 kg + recibido 30 kg − vendido 8 kg = **62 kg**; 21 kg en Sala
  y 41 kg en Resguardo. Ningún lote queda negativo.
- Lotes: 2 iniciales + 6 recepciones + 6 destinos de traslado = 14.
- Auditoría: 28 movimientos (8 `ENTRADA`, 8 `VENTA`, 6 `TRASLADO SALIDA` y 6
  `TRASLADO ENTRADA`). Para los 14 lotes se cumple
  `sum(movements.quantity) == lot.quantity`; la suma total de movimientos es
  62 kg, igual al stock restante.

## 5. Medición real

Corrida registrada el **2026-11-29 a las 18:50 (America/Santiago)** en esta
máquina, desde el worktree `v3-emp-load-benchmark`.

Entorno:

| Elemento | Valor |
| --- | --- |
| Sistema | Windows, PowerShell |
| JDK de ejecución | Eclipse Temurin **25.0.3** |
| `release` de compilación | **21** (configuración del `pom.xml`) |
| Spring Boot | 3.5.6 |
| Base de datos de la prueba | H2 **2.3.232**, `MODE=MariaDB`, `jdbc:h2:mem:emporio-stress`, `LOCK_TIMEOUT=10000`, pool Hikari de 32 conexiones |
| Maven | wrapper 3.9.9, Surefire 3.5.4 |
| Memoria | `MAVEN_OPTS=-Xmx512m` |

Comando exacto (en PowerShell hay que **entrecomillar** `-Dtest` porque la coma
separa arrays):

```powershell
$env:MAVEN_OPTS = "-Xmx512m"
.\mvnw.cmd -B -f verification/pom.xml test "-Dtest=StressConcurrencyTest,ConcurrencyTest,RendimientoTest"
```

### 5.1 Conteo de tests y tiempos por clase

Salida real de Surefire:

| Clase | Tests | Fallos | Errores | Omitidos | Tiempo |
| --- | ---: | ---: | ---: | ---: | ---: |
| `ConcurrencyTest` | 2 | 0 | 0 | 0 | 3.518 s |
| `StressConcurrencyTest` | 3 | 0 | 0 | 0 | 2.062 s |
| `RendimientoTest` | 3 | 0 | 0 | 0 | 22.03 s |
| **Total** | **8** | **0** | **0** | **0** | **36.803 s** (total Maven) |

`BUILD SUCCESS`. El tiempo total incluye el arranque de los contextos Spring y
el trabajo de `RendimientoTest`; la clase de estrés arrancó en 1.123 s dentro de
esta corrida.

Como comprobación adicional, la suite completa
(`.\mvnw.cmd -B -f verification/pom.xml test`) ejecutó **160 tests, 0 fallos,
0 errores** en 43.643 s, incluida esta clase nueva.

### 5.2 Líneas `STRESS|` de la corrida

Salida literal de la prueba (los milisegundos son los observados):

```text
STRESS|escenario=mixto|hilos=20|recepciones=6|ventas=8|traslados=6|timeouts=0|errores=0|lotes=14|movimientos=28|inicial=40.000|recibido=30|vendido=8|restante=62.000|frente=21.000|fondo=41.000|ms=187|ms_hilo_max=180
STRESS|escenario=ventas-cruzadas|hilos=14|orden=A-B/B-A|ventas_ok=14|timeouts=0|errores=0|inicial=60.000|vendido=28.000|restante=32.000|movimientos=34|ms=245|ms_hilo_max=222
STRESS|escenario=anulacion-concurrente|hilos=12|anulaciones_ok=1|business_exception=11|timeouts=0|tramos=2|stock_inicial=6.000|stock_final=6.000|ms=29|ms_hilo_max=25
```

Resumen:

| Escenario | Hilos | Operaciones OK | Timeouts | Errores | Tiempo pared | Hilo más lento |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Ventas cruzadas | 14 | 14 ventas | 0 | 0 | 245 ms | 222 ms |
| Anulación concurrente | 12 | 1 anulación; 11 `BusinessException` | 0 | 0 | 29 ms | 25 ms |
| Recepción + venta + traslado | 20 | 20 | 0 | 0 | 187 ms | 180 ms |

### 5.3 Estabilidad entre corridas

Se ejecutó la clase `StressConcurrencyTest` siete veces en total: una aislada en
frío, dos dentro de corridas combinadas, tres veces seguidas y una más dentro de
la suite completa. Los conteos no variaron nunca: 14/14 ventas, 1/11
anulaciones, 20/20 operaciones mixtas, **0 timeouts y 0 errores en todas las
corridas**. Los tiempos de pared observados fueron:

| Escenario | Tiempo pared (7 corridas) | Hilo más lento |
| --- | ---: | ---: |
| Ventas cruzadas | 163–364 ms | 158–358 ms |
| Anulación concurrente | 18–74 ms | 15–40 ms |
| Recepción + venta + traslado | 144–603 ms | 137–453 ms |

Las variaciones provienen del arranque en frío de la JVM, la planificación de
hilos de Windows y la contención real por las filas de producto. No se
observaron deadlocks ni timeouts de bloqueo de H2 en ninguna corrida.

## 6. Cómo leer estos números

- **La corrección no depende del tiempo**: los tests no imponen umbrales de
  velocidad. Un deadlock o un timeout de bloqueo aparece como una excepción
  inesperada y hace fallar el test.
- El caso de anulación es el más rápido porque, tras la primera transacción
  ganadora, las otras 11 solo esperan la fila de `Sale` y fallan de inmediato
  con `BusinessException`; no llegan a tocar los lotes.
- Los escenarios con más hilos tardan más porque todas las operaciones compiten
  por el mismo bloqueo pesimista de producto. Eso es el comportamiento buscado:
  serialización corta y predecible en vez de carreras sobre el stock.
- La igualdad exacta de las sumas (`60 == 28 + 32`, `6 == 6`, `40 + 30 − 8 ==
  62`) y la igualdad por lote entre movimientos y cantidad son las verdaderas
  aserciones de la prueba; los milisegundos son evidencia complementaria.

## 7. Configuración aislada de la prueba

El test no modifica `application-test.properties` ni ningún `pom.xml`. La
configuración especial vive en la anotación de la clase:

```java
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:emporio-stress;MODE=MariaDB;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
        "spring.datasource.hikari.maximum-pool-size=32"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class StressConcurrencyTest extends DomainTestSupport { ... }
```

- **Base separada** (`emporio-stress`): no comparte estado con los demás tests,
  que usan `jdbc:h2:mem:emporio`.
- **`LOCK_TIMEOUT=10000`**: el valor por omisión de H2 es 1 s. Con 20 hilos
  legítimamente en cola por una fila, 1 s podría expirar y parecer un deadlock.
  Con 10 s, un deadlock real de H2 se reporta como error y una espera normal
  termina muy por debajo del límite.
- **Pool de 32 conexiones**: permite que los 20 hilos del escenario mixto tengan
  conexión simultánea; con el pool por omisión (10) parte de la concurrencia se
  convertiría en espera de conexión, no de fila.
- **`NOT_SUPPORTED`**: evita que la transacción de JUnit oculte las escrituras a
  los hilos y que las lecturas finales vean datos no confirmados.
- **Hilos daemon**: si un escenario se colgara, la JVM de Surefire no queda
  atrapada; además el test principal usa `Future.get` con límite y
  `shutdownNow()`.

## 8. Reproducción

```powershell
$env:MAVEN_OPTS = "-Xmx512m"
.\mvnw.cmd -B -f verification/pom.xml test "-Dtest=StressConcurrencyTest,ConcurrencyTest,RendimientoTest"
```

Para ejecutar solo el estrés:

```powershell
$env:MAVEN_OPTS = "-Xmx512m"
.\mvnw.cmd -B -f verification/pom.xml test "-Dtest=StressConcurrencyTest"
```

La evidencia queda en:

- consola: líneas `STRESS|...`;
- `verification/target/surefire-reports/cl.emporio.StressConcurrencyTest.txt`;
- reporte HTML: `verification/target/surefire-reports/`.

## 9. Límites y compatibilidad

- La medición se hizo sobre **H2 en modo MariaDB**. InnoDB en MariaDB usa
  bloqueos de fila y detección de deadlocks algo distintas, pero el orden total
  de adquisición de bloqueos es la garantía independiente del motor; el test de
  integración con MariaDB real (`MariaDbSmokeIT`) cubre el motor de producción,
  no este estrés.
- No es un benchmark de throughput: mide correctitud bajo contención y deja
  cifras de tiempo solo como referencia de esta máquina. Para capacidad habría
  que medir con más hilos, más productos y MariaDB real.
- Los tests de estrés crean y limpian sus propios datos en cada ejecución
  (`DomainTestSupport.@BeforeEach`), pero no usan rollback: la base
  `emporio-stress` es exclusiva de esta clase.
- No se agregaron dependencias ni se modificaron fuentes de producción,
  `pom.xml`, `application-test.properties` ni tests existentes. Solo se agregó
  `StressConcurrencyTest.java` y este documento.

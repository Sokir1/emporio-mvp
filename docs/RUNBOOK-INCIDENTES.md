# Runbook de incidentes de Emporio

Guía operativa para los cuatro incidentes que más afectan al Emporio: pérdida o corrupción de datos, esperas por bloqueo de stock, descuadre entre lotes y movimientos, y bloqueos de acceso por intentos fallidos. Está escrita para una instalación local/LAN de una sola instancia, con MariaDB 11.4, Spring Boot 3.5 y dos formas de despliegue: el stack Docker de `docker-compose.yml` y el paquete Windows que arranca `Emporio.ps1` (en el repositorio, `Escritorio/Emporio.ps1`).

Antes de ejecutar cualquier paso: identifica la instalación, guarda evidencia (hora, `requestId`, archivo de log), no borres datos y no cambies contraseñas en caliente sin respaldo. Los comandos de Docker se ejecutan desde el directorio que contiene `docker-compose.yml` (la raíz del repositorio en desarrollo); los del escritorio, desde la carpeta `Sistema` del paquete instalado (por ejemplo, `C:\Emporio\Sistema`).

## 1. Reglas generales y severidad

| Nivel | Ejemplos | Primera acción |
| --- | --- | --- |
| P1 | La web no responde, no se puede vender, hay stock negativo o datos alterados, se sospecha acceso no autorizado | Avisar a administración, preservar evidencia, detener escrituras si hay corrupción activa |
| P2 | Ventas lentas por bloqueos, un usuario no puede entrar, falla el respaldo | Diagnosticar y mitigar en la ventana actual |
| P3 | Un bloqueo de login aislado, un reporte que no cuadra en un lote | Resolver con el usuario y registrar el caso |

Reglas que no se negocian:

- Toma un respaldo antes de modificar la base. Si el incidente es de datos, el respaldo es la red de seguridad.
- No edites una migración de Flyway ya aplicada (`V1`, `V2`); los cambios van en una migración nueva (ADR 0004).
- No borres movimientos para “cuadrar” un lote: el historial es la auditoría. Se corrige con un movimiento compensatorio o se restaura un respaldo.
- No uses `docker compose down -v` ni `.\scripts\docker.ps1 reset` durante un incidente: borran la base.
- No pongas contraseñas en la línea de comandos ni en un script versionado; usa `MYSQL_PWD`, `--defaults-extra-file` o los archivos de credenciales del paquete.
- Registra cada comando destructivo y quién lo aprobó. En producción, dos personas para una restauración.

## 2. Respaldo y restauración verificada

### 2.1 Respaldo en Docker

El respaldo lógico usa `mariadb-dump` con una transacción consistente. `--single-transaction` no bloquea las filas InnoDB; `--routines`, `--triggers` y `--hex-blob` conservan objetos y bytes. No hay respaldo incremental ni point-in-time: el RPO es el último dump.

```powershell
New-Item -ItemType Directory -Force .\respaldos | Out-Null
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$archivo = ".\respaldos\emporio-$stamp.sql"

docker compose exec -T db sh -c 'MYSQL_PWD="$MARIADB_ROOT_PASSWORD" mariadb-dump -u root --single-transaction --routines --triggers --hex-blob --default-character-set=utf8mb4 --result-file=/tmp/emporio.sql --databases emporio'
if ($LASTEXITCODE -ne 0) { throw 'mariadb-dump falló' }
docker compose cp db:/tmp/emporio.sql $archivo
docker compose exec -T db rm -f /tmp/emporio.sql

Get-Item $archivo | Select-Object FullName, Length, LastWriteTime
$hash = (Get-FileHash $archivo -Algorithm SHA256).Hash
"$hash  $([IO.Path]::GetFileName($archivo))" | Set-Content "$archivo.sha256"
$hash
```

Si el archivo pesa muy poco o `mariadb-dump` devolvió error, el respaldo no sirve: no lo archives como válido. No uses `>` de PowerShell para redirigir el dump; `docker compose cp` conserva los bytes y evita problemas de codificación.

### 2.2 Respaldo en el escritorio

En el paquete instalado, el menú **Opciones → Guardar copia de seguridad** ejecuta `Emporio.ps1 -Accion Respaldar` y escribe en `Sistema\respaldos\emporio-yyyyMMdd-HHmmss.sql`. También se guarda una copia diaria al arrancar (`emporio-yyyyMMdd.sql`) si todavía no existe.

```powershell
$Sistema = 'C:\Emporio\Sistema'   # ajusta a la ruta real del paquete
& "$Sistema\Emporio.ps1" -Accion Respaldar
Get-ChildItem "$Sistema\respaldos\emporio-*.sql" |
  Sort-Object LastWriteTime -Descending |
  Select-Object -First 5 Name, Length, LastWriteTime
```

El respaldo usa `mariadb-dump` con `--single-transaction --routines --triggers --hex-blob --default-character-set=utf8mb4` y la cuenta root local de `datos\administracion.ini`. Copia el archivo fuera del equipo: un respaldo que solo vive en el mismo disco no protege de una falla de hardware.

### 2.3 Simulacro de restauración verificada (Docker)

No se considera un respaldo válido hasta que se restauró y se comprobó. Hazlo en una instancia desechable, nunca sobre la base en uso.

```powershell
$archivo = '.\respaldos\emporio-AAAAMMDD-HHMMSS.sql'
$hashEsperado = ((Get-Content "$archivo.sha256") -split '\s+')[0]
$hashActual = (Get-FileHash $archivo -Algorithm SHA256).Hash
if ($hashActual -ne $hashEsperado) { throw 'El checksum no coincide: respaldo corrupto' }

docker rm -f emporio-verificacion 2>$null
docker run -d --name emporio-verificacion `
  -e MARIADB_ROOT_PASSWORD=verificacion-local `
  -p 127.0.0.1:3310:3306 `
  mariadb:11.4

# Espera a que MariaDB acepte conexiones (20-30 s)
for ($i = 0; $i -lt 30; $i++) {
  docker exec emporio-verificacion sh -c 'MYSQL_PWD="$MARIADB_ROOT_PASSWORD" mariadb-admin ping --silent' 2>$null
  if ($LASTEXITCODE -eq 0) { break }
  Start-Sleep -Seconds 1
}

docker cp $archivo emporio-verificacion:/tmp/backup.sql
docker exec emporio-verificacion sh -c 'MYSQL_PWD="$MARIADB_ROOT_PASSWORD" mariadb -u root < /tmp/backup.sql'
```

Comprueba que el esquema y los datos llegaron completos:

```sql
-- En la instancia de verificación
SELECT version, description, success
FROM flyway_schema_history
ORDER BY installed_rank;

SELECT COUNT(*) AS productos FROM products;
SELECT COUNT(*) AS lotes FROM lots;
SELECT COUNT(*) AS ventas FROM sales;
SELECT COUNT(*) AS movimientos FROM movements;

SELECT COUNT(*) AS discrepancias
FROM (
  SELECT l.id
  FROM lots l
  LEFT JOIN movements m ON m.lot_id = l.id
  GROUP BY l.id, l.quantity
  HAVING l.quantity <> COALESCE(SUM(m.quantity), 0)
) d;
```

La última consulta debe devolver `0`. Si el respaldo era de una base con datos de prueba insertados fuera del servicio, puede haber discrepancias esperadas; anótalas antes de dar el simulacro por válido. Cierra y elimina la instancia:

```powershell
docker rm -f emporio-verificacion
```

Registra en la bitácora: fecha, responsable, archivo, SHA-256, versión de Flyway, conteos, resultado de la conciliación y tiempo de restauración.

### 2.4 Restauración real en Docker

Se hace con la aplicación detenida para que no haya escrituras durante la carga. Toma un respaldo de seguridad del estado actual aunque esté corrupto: sirve para comparar y para volver atrás si la restauración elige el archivo equivocado.

```powershell
# 1. Respaldo de seguridad del estado actual
docker compose exec -T db sh -c 'MYSQL_PWD="$MARIADB_ROOT_PASSWORD" mariadb-dump -u root --single-transaction --routines --triggers --hex-blob --default-character-set=utf8mb4 --result-file=/tmp/antes.sql --databases emporio'
docker compose cp db:/tmp/antes.sql .\respaldos\antes-de-restaurar-$(Get-Date -Format 'yyyyMMdd-HHmmss').sql

# 2. Detener solo la aplicación (MariaDB sigue disponible)
docker compose stop app

# 3. Cargar el respaldo elegido
docker compose cp .\respaldos\emporio-AAAAMMDD-HHMMSS.sql db:/tmp/emporio-restaurar.sql
docker compose exec -T db sh -c 'MYSQL_PWD="$MARIADB_ROOT_PASSWORD" mariadb -u root < /tmp/emporio-restaurar.sql'
docker compose exec -T db rm -f /tmp/emporio-restaurar.sql

# 4. Arrancar y verificar
docker compose start app
docker compose logs --tail=100 app
```

Flyway debe reportar el esquema al día; la aplicación valida con `ddl-auto=validate`. Verifica `/actuator/health`, `/login`, un inicio de sesión y una consulta de inventario. Si la restauración falla, no vuelvas a cargar el mismo archivo una y otra vez: revisa el error de MariaDB, el checksum y el espacio en disco; si es necesario, restaura el respaldo “antes de restaurar”.

### 2.5 Restauración en el escritorio

El paquete no trae un botón de restauración. El procedimiento es una ventana de mantenimiento y debe probarse antes en un equipo o carpeta de prueba. En la instalación real:

1. Detén Emporio con **Opciones → Apagar Emporio** o `Emporio.ps1 -Accion Detener`. Esto detiene la aplicación y MariaDB. El menú guarda una copia antes de apagar; `Emporio.ps1 -Accion Detener` no la guarda, así que respalda primero si usas el script.
2. Inicia solo MariaDB con los binarios del paquete. El archivo de configuración es `datos\base\my.ini`:

   ```powershell
   $Sistema = 'C:\Emporio\Sistema'
   $maria = "$Sistema\runtime\mariadb\bin\mariadbd.exe"
   $ini = "$Sistema\datos\base\my.ini"
   Start-Process -FilePath $maria -ArgumentList @("--defaults-file=$ini", '--bind-address=127.0.0.1', '--console') -WindowStyle Hidden
   # Espera a que responda; si no responde, revisa datos\base-error.log
   & "$Sistema\runtime\mariadb\bin\mariadb-admin.exe" --defaults-extra-file="$Sistema\datos\administracion.ini" ping
   ```

3. Restaura con el cliente del paquete. El dump incluye `CREATE DATABASE` y `USE emporio`, así que se carga sobre la base `emporio`:

   ```powershell
   $mariadb = "$Sistema\runtime\mariadb\bin\mariadb.exe"
   $admin = "$Sistema\datos\administracion.ini"
   $backup = "$Sistema\respaldos\emporio-AAAAMMDD-HHMMSS.sql"

   & $mariadb "--defaults-extra-file=$admin" -e "DROP DATABASE IF EXISTS emporio; CREATE DATABASE emporio CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
   if ($LASTEXITCODE -ne 0) { throw 'No se pudo recrear la base' }

   # Redirección de stdin con Start-Process: conserva los bytes del dump
   $restauracion = Start-Process -FilePath $mariadb `
     -ArgumentList @("--defaults-extra-file=$admin", '--default-character-set=utf8mb4', 'emporio') `
     -RedirectStandardInput $backup -NoNewWindow -Wait -PassThru
   if ($restauracion.ExitCode -ne 0) { throw 'La restauración falló' }
   ```

4. Detén MariaDB y arranca Emporio normal:

   ```powershell
   & "$Sistema\runtime\mariadb\bin\mariadb-admin.exe" --defaults-extra-file="$Sistema\datos\administracion.ini" shutdown
   & "$Sistema\Emporio.ps1" -Accion Iniciar
   ```

   Verifica login, `/actuator/health`, un producto y un movimiento reciente.

Si no puedes iniciar MariaDB solo, restaura en un equipo de prueba con el mismo paquete y copia el directorio `datos\base` solo con la base detenida. No copies archivos de una base en caliente.

### 2.6 Frecuencia y evidencia

- Respaldo automático diario y uno manual antes de cada cambio de esquema o operación riesgosa.
- Simulacro de restauración al menos una vez al mes (o antes de un cambio grande), en una instancia desechable.
- Conserva al menos 7 copias diarias y 4 semanales fuera del equipo; define la retención con el negocio.
- Si se necesita un RPO menor a 24 horas, evaluar binlogs de MariaDB y restauración point-in-time; hoy no están configurados y no forman parte de este procedimiento.
- Bitácora mínima: fecha y hora, operador, archivo, SHA-256, tamaño, versión Flyway, conteos, resultado de conciliación, tiempo de restauración y observaciones.

## 3. Diagnóstico de esperas por `SELECT ... FOR UPDATE`

### 3.1 Qué está pasando

Toda escritura de stock pasa por `InventoryService.lockProduct`, que llama a `ProductRepository.lockById` con `@Lock(PESSIMISTIC_WRITE)`. Hibernate emite `SELECT ... FOR UPDATE` sobre la fila de `products` y MariaDB mantiene el lock hasta el `commit` o `rollback`. La venta acumula los ids en un `TreeMap` y los bloquea en orden ascendente; la anulación bloquea la venta y después los productos de sus líneas. El diseño evita la espera circular, pero serializa ventas del mismo producto y hace que una transacción larga bloquee a las demás (ADR 0002).

Síntomas típicos: una venta o recepción queda “pensando”, sube el p95, aparecen timeouts de Hikari, y a los ~50 s (valor por defecto de `innodb_lock_wait_timeout`) la petición termina en error 500. No hay timeout de lock configurado en la aplicación ni reintentos automáticos.

### 3.2 Primeros comandos

```powershell
docker compose ps
docker compose logs --since 15m app | Select-String 'Lock wait|deadlock|timeout|ERROR|requestId'
curl.exe -s http://127.0.0.1:8080/actuator/health
```

Busca el `requestId` en los logs y revisa si el error es de negocio (422, stock insuficiente) o de base (500, lock timeout). Para ver el pool:

```powershell
# Define ADMIN_USERNAME o reemplaza por el usuario ADMIN; curl pedirá la clave
curl.exe -s -u "$env:ADMIN_USERNAME" http://127.0.0.1:8080/actuator/metrics/hikaricp.connections.pending
```

Si `pending` crece, hay hilos esperando conexión o transacciones atascadas. Entra a MariaDB:

```powershell
docker compose exec db sh -c 'MYSQL_PWD="$MARIADB_ROOT_PASSWORD" mariadb -u root emporio'
```

### 3.3 Consultas de diagnóstico

```sql
-- Transacciones abiertas, de la más vieja a la más nueva
SELECT trx_id, trx_state, trx_started,
       TIMESTAMPDIFF(SECOND, trx_started, NOW()) AS edad_s,
       trx_mysql_thread_id AS hilo, trx_isolation_level,
       trx_rows_locked, trx_query
FROM information_schema.INNODB_TRX
ORDER BY trx_started;

-- Quién espera a quién
SELECT w.REQUESTING_ENGINE_TRANSACTION_ID AS trx_espera,
       w.BLOCKING_ENGINE_TRANSACTION_ID   AS trx_bloquea,
       r.trx_mysql_thread_id              AS hilo_espera,
       b.trx_mysql_thread_id              AS hilo_bloquea,
       r.trx_query                        AS consulta_espera,
       b.trx_query                        AS consulta_bloquea
FROM performance_schema.data_lock_waits w
LEFT JOIN information_schema.INNODB_TRX r
       ON r.trx_id = w.REQUESTING_ENGINE_TRANSACTION_ID
LEFT JOIN information_schema.INNODB_TRX b
       ON b.trx_id = w.BLOCKING_ENGINE_TRANSACTION_ID;

-- Locks sobre products: el LOCK_DATA es el id del producto
SELECT ENGINE_TRANSACTION_ID AS trx, THREAD_ID, OBJECT_NAME, INDEX_NAME,
       LOCK_TYPE, LOCK_MODE, LOCK_STATUS, LOCK_DATA
FROM performance_schema.data_locks
WHERE OBJECT_NAME = 'products'
ORDER BY ENGINE_TRANSACTION_ID;

-- Estado general: busca TRANSACTIONS y LATEST DETECTED DEADLOCK
SHOW ENGINE INNODB STATUS\G
```

También sirve `SHOW FULL PROCESSLIST;`: una conexión `emporio_app` en estado `Sleep` con una transacción vieja suele ser una transacción que quedó abierta; una conexión en `Updating` o `Waiting for lock` es una espera normal. Una espera (`trx_state = 'LOCK WAIT'`) con un `LOCK_DATA` igual al id de un producto confirma la contención sobre ese producto. Si `performance_schema` está deshabilitado, las tablas `data_locks` y `data_lock_waits` no devuelven filas; usa `INNODB_TRX` y `SHOW ENGINE INNODB STATUS` como respaldo.

### 3.4 Interpretación

| Señal | Causa probable | Acción |
| --- | --- | --- |
| `trx_state = LOCK WAIT`, varias transacciones sobre el mismo producto | Ventas concurrentes o una transacción lenta | Esperar a la ganadora; revisar duración y consultas |
| Transacción con `trx_query` nulo y `edad_s` alta | Sesión manual o aplicación que no cerró la transacción | Confirmar el origen; `KILL` solo con aprobación |
| `LATEST DETECTED DEADLOCK` en `INNODB STATUS` | Dos transacciones tomaron locks en orden distinto | Revisar la ruta nueva; la app ordena ids, pero una consulta manual o un cambio futuro puede romperlo |
| `Lock wait timeout exceeded` (1205) | Espera mayor a 50 s | Identificar el blocker; no subir el timeout como solución |
| `Deadlock found` (1213) | MariaDB eligió una víctima | La víctima se revierte; revisar por qué se formó el ciclo |
| `hikaricp_connections_pending` alto | Pool agotado por esperas | Resolver el bloqueo; reiniciar solo como último recurso |

### 3.5 Mitigación segura

- Identifica el hilo bloqueador con las consultas anteriores. Si es una sesión manual abandonada o una transacción de mantenimiento, `KILL <trx_mysql_thread_id>` revierte esa transacción; hazlo solo con aprobación y después de capturar la evidencia.
- Si el bloqueador es una petición de la aplicación, espera a que termine. Reiniciar la aplicación corta las peticiones en curso (las transacciones que no alcancen a confirmar se revierten) y cierra todas las sesiones: úsalo solo si la espera no se resuelve y con aviso a los usuarios.
- No aumentes `innodb_lock_wait_timeout` para “arreglar” el síntoma; solo alarga la espera del usuario. Si lo cambias para una prueba, restáuralo.
- Si la contención es recurrente por ventas con muchos productos o por el lock grueso por producto, reduce el tamaño de las operaciones, evita tareas pesadas en horario de venta y registra el caso para evaluar locks por lote (ADR 0002).
- Para ver qué hace la JVM, si el runtime incluye `jcmd` usa `jcmd <pid> Thread.print`; en Docker puedes pedir un volcado con `docker compose exec app sh -c 'kill -3 1'` y leerlo en los logs. Busca hilos `http-nio` detenidos en JDBC o en `InventoryService`.

Después del incidente, guarda `SHOW ENGINE INNODB STATUS`, las filas de `data_lock_waits`, los `requestId` y los tiempos. Si se repite, es una señal para revisar el diseño de bloqueo, no solo la infraestructura.

## 4. Conciliación de stock contra movimientos

### 4.1 La invariante

Para cada lote debe cumplirse:

```text
sum(movements.quantity) == lots.quantity
```

Cada cambio de cantidad de un lote escribe un `Movement` con el signo del efecto: `ENTRADA` positivo, `VENTA` negativo, `TRASLADO SALIDA` negativo, `TRASLADO ENTRADA` positivo, `AJUSTE` con el delta, `CALIDAD` en cero y `ANULACIÓN` positivo. Los traslados crean un lote destino con su `TRASLADO ENTRADA`, y la anulación repone exactamente lo vendido. La invariante es de aplicación, no una restricción de fila, porque cruza `lots` y `movements` (ADR 0010).

### 4.2 Detección

En MariaDB:

```sql
SELECT l.id AS lote, l.code AS codigo, l.quantity AS stock_lote,
       COALESCE(SUM(m.quantity), 0) AS suma_movimientos,
       l.quantity - COALESCE(SUM(m.quantity), 0) AS diferencia
FROM lots l
LEFT JOIN movements m ON m.lot_id = l.id
GROUP BY l.id, l.code, l.quantity
HAVING l.quantity <> COALESCE(SUM(m.quantity), 0)
ORDER BY ABS(l.quantity - COALESCE(SUM(m.quantity), 0)) DESC;
```

Si no devuelve filas, está consistente. Si devuelve filas, el signo de `diferencia` orienta: positivo significa que el lote tiene más stock que movimientos (falta un movimiento positivo o sobra stock); negativo, lo contrario. Revisa también que no haya stock negativo (`SELECT * FROM lots WHERE quantity < 0;`).

Con la API v1 desplegada, un `ADMIN` puede abrir en el navegador `GET /api/v1/reconciliation`; devuelve `consistent`, `checkedLots` y `discrepancies` con `lotQuantity`, `movementSum` y `difference`. El reporte ejecutivo (`/reportes/ejecutivo`, solo `ADMIN`) muestra la misma conciliación y permite exportar el CSV. En una base recién sembrada con `docker/demo/seed.sql`, las filas de demostración incluyen su `ENTRADA`, así que no deberían aparecer como discrepancia.

### 4.3 Investigación

1. Repite la consulta por lote y mira el historial completo:

   ```sql
   SELECT id, created_at, kind, quantity, actor, reason, sale_id
   FROM movements
   WHERE lot_id = <LOTE>
   ORDER BY created_at, id;

   SELECT id, code, product_id, location_id, quantity, unit_cost,
          received_on, expires_on, quality
   FROM lots
   WHERE id = <LOTE>;
   ```

2. Compara la suma con el stock y revisa los `kind` y `reason`; un `AJUSTE`, una anulación o una venta explican la diferencia. Un `CALIDAD` con `quantity = 0` no la explica por sí solo, pero puede señalar el momento en que el lote cambió de estado.
3. Busca el origen: ¿el lote se creó con `receive`/`transfer` o con un `INSERT` directo? Los datos de prueba o scripts externos que insertan lotes sin movimientos rompen la invariante por diseño. El seed oficial sí crea movimientos; una carga manual no.
4. Correlaciona con los logs por `requestId`, usuario, fecha y despliegues recientes. Revisa también si hubo una migración, una restauración parcial o una sesión SQL manual en el momento del descuadre.
5. Si hay varias diferencias o stock negativo, considera un P1: detén escrituras (`docker compose stop app`), toma un dump del estado actual y conserva los logs antes de reparar. No sigas operando sobre datos que pueden estar corrompiéndose.

### 4.4 Reparación

Elige la fuente de verdad antes de tocar nada. Hay tres caminos, en orden de preferencia:

1. **Restaurar un respaldo conocido.** Si la corrupción es reciente, está acotada y tienes un respaldo verificado, es la opción más segura. Detén la aplicación, restaura (sección 2) y vuelve a ejecutar la conciliación. Asume la pérdida de las operaciones posteriores al respaldo; regístralas y vuelve a cargarlas desde la interfaz si corresponde.
2. **El stock físico es la verdad y falta el movimiento.** Calcula `diferencia = lote.quantity - suma_movimientos` y registra un movimiento compensatorio `AJUSTE` por esa diferencia **sin cambiar `lots.quantity`**. Hazlo en una transacción, con respaldo previo, motivo explícito, actor y aprobación:

   ```sql
   START TRANSACTION;
   INSERT INTO movements (lot_id, sale_id, created_at, kind, quantity, actor, reason)
   VALUES (<LOTE>, NULL, NOW(6), 'AJUSTE', <DIFERENCIA>, 'admin', 'Conciliación manual <incidente>');
   COMMIT;
   ```

   `created_at` se guarda en la hora de negocio `America/Santiago` (el resto de la aplicación escribe así). Si el servidor MariaDB está en UTC, no uses `NOW(6)` a ciegas: toma la hora de los logs o calcula el offset vigente antes de insertar, para que el movimiento quede en el orden correcto del historial.

   Verifica de inmediato que la diferencia volvió a cero. No uses el ajuste normal de la pantalla para este caso: `InventoryService.adjust` cambia el lote en el mismo delta que escribe el movimiento, así que conserva la brecha en lugar de cerrarla.
3. **El libro de movimientos es la verdad y el lote está mal.** Actualiza `lots.quantity` a la suma de movimientos en una transacción controlada, con respaldo y aprobación. Es una intervención excepcional: no genera un movimiento nuevo porque el libro ya representa la realidad; documenta el motivo y revisa por qué la fila del lote quedó mal.

Nunca borres ni edites movimientos para ocultar una diferencia. Si un movimiento está mal, agrega el compensatorio con su motivo y conserva la historia. Si la causa es un bug, corrige el código y agrega una prueba de regresión antes de reparar los datos.

### 4.5 Prevención

- Todas las escrituras de stock deben pasar por `InventoryService`; ningún repositorio ni script debe modificar `lots.quantity` por su cuenta.
- Los datos de demostración y las pruebas deben crear stock con `receive`/`sell`/`transfer` o insertar también sus movimientos.
- Ejecuta la conciliación en la rutina diaria/semanal y revisa el reporte ejecutivo. Si se agrega una alerta, que sea sobre `discrepancias > 0`, no sobre el total de lotes.
- Mantén la prueba de integración con MariaDB real (`MariaDbFullFlowIT`) y el test de contrato de la API; ambos verifican la invariante después de ventas, anulaciones y traslados.

## 5. Bloqueos de login y rotación de credenciales

### 5.1 Cómo funciona el bloqueo

`LoginAttemptService` mantiene en memoria un mapa por **par `usuario + IP`** con ventana deslizante. Por defecto: **5 fallos en 15 minutos** bloquean ese par por **15 minutos**. Un login correcto llama a `exito()` y limpia **solo el par que acertó**: los bloqueos de las demás IPs se conservan. La **cuenta** solo se cierra cuando hay pares bloqueados de **al menos tres IPs distintas** (`estaBloqueadoUsuario`): con una o dos IPs castigadas el dueño todavía puede entrar desde un origen nuevo; a partir de tres el patrón ya es distribuido y el `UserDetailsService` marca la cuenta como bloqueada. Antes de que Spring Security valide las credenciales, `LoginBloqueoFiltro` corta el `POST /login` de un par bloqueado, audita `LOGIN_BLOQUEADO` con el usuario y la IP del intento y redirige a `/login/bloqueado?minutos=N`. Un `@Scheduled` limpia los vencidos cada 5 minutos y hay un tope de 10.000 registros.

El estado vive en la memoria del proceso: **reiniciar la aplicación borra todos los bloqueos** y también todas las sesiones. Con varias instancias, cada una lleva su propio contador; hoy la instalación es de una sola instancia. La página de bloqueo es `/login/bloqueado?minutos=N` y no revela si la contraseña era correcta. Los eventos quedan en el logger `AUDIT`:

```text
ts=... evento=LOGIN_FALLIDO usuario="..." actor="..." ip="..." resultado=... requestId="..." detalle="..."
ts=... evento=BLOQUEO usuario="..." actor="..." ip="..." resultado=... requestId="..." detalle="..."
ts=... evento=LOGIN_BLOQUEADO usuario="..." actor="..." ip="..." resultado=... requestId="..." detalle="..."
```

### 5.2 Diagnóstico

```powershell
# Docker
docker compose logs --since 2h app | Select-String 'evento=(BLOQUEO|LOGIN_BLOQUEADO|LOGIN_FALLIDO)'

# Escritorio: log de la aplicación
Select-String -Path 'C:\Emporio\Sistema\datos\aplicacion-salida.log' -Pattern 'evento=(BLOQUEO|LOGIN_BLOQUEADO|LOGIN_FALLIDO)' |
  Select-Object -Last 50
```

Revisa IP, usuario, frecuencia y si los intentos vienen de un equipo conocido. Un usuario que se equivocó de clave es distinto de una ráfaga desde una IP desconocida. El contador de Prometheus `emporio_seguridad_bloqueos_login_total` confirma bloqueos nuevos; no incrementa en cada reintento de una cuenta ya bloqueada. No compartas hashes ni detalles de credenciales en la respuesta al usuario.

### 5.3 Contención y desbloqueo

- **Ataque de fuerza bruta desde una IP:** bloquea esa IP en el cortafuegos o en el proxy inverso y aplica rate limiting a `/login`. No desactives el límite de intentos como “solución”; si lo cambias temporalmente, documenta y restaura los valores.
- **Ataque distribuido desde muchas IPs:** el contador en memoria no alcanza. Contén en el borde (WAF/proxy), revisa `AUDIT` y considera MFA, que hoy no está implementado.
- **Usuario legítimo bloqueado:** espera los minutos que indica la página (por defecto 15) o reinicia la aplicación para limpiar el estado en memoria. El reinicio invalida todas las sesiones y los contadores; avisa y hazlo en horario de baja actividad.
- **Administrador bloqueado pero con la clave correcta:** reinicia la aplicación, entra y rota la clave; revisa los intentos previos. Si el ataque sigue, bloquea el origen antes de reiniciar.

Reinicio en Docker y en escritorio:

```powershell
docker compose restart app
# o, en el paquete Windows:
& 'C:\Emporio\Sistema\Emporio.ps1' -Accion Detener
& 'C:\Emporio\Sistema\Emporio.ps1' -Accion Iniciar
```

Después del reinicio verifica `/actuator/health`, `/login` y un `LOGIN_OK` en `AUDIT`. No reinicies en bucle: si el bloqueo vuelve, hay un atacante o una aplicación reintentando credenciales.

### 5.4 Rotación normal de la clave de administrador

1. Inicia sesión como `ADMIN`.
2. Entra a **Mi cuenta** (`/mi-cuenta/clave`) y cambia la clave con la actual.
3. La sesión se invalida; vuelve a entrar con la nueva clave y confirma `CAMBIO_CLAVE` y `LOGIN_OK` en `AUDIT`.
4. Si hay Prometheus scrapeando con `ADMIN_PASSWORD`, actualiza el archivo de contraseña o recrea el contenedor de Prometheus; si no, el scrape responderá 401.
5. No cambies solo `ADMIN_PASSWORD` en `.env`: `Bootstrap` solo la lee cuando `app_users` está vacía. En un volumen ya inicializado no rota la clave.

### 5.5 Recuperación de emergencia si se perdió la clave del único ADMIN

Haz un respaldo antes de tocar `app_users` y conserva el hash anterior por si hay que revertir. La opción preferida es actualizar `password_hash` con un BCrypt nuevo.

Genera el hash sin dejar la clave en el historial. Con Docker:

```powershell
$clave = Read-Host -AsSecureString 'Nueva clave temporal (12-72 bytes)'
$bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($clave)
try {
  $texto = [Runtime.InteropServices.Marshal]::PtrToStringAuto($bstr)
} finally {
  [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
}
$bytes = [Text.Encoding]::UTF8.GetByteCount($texto)
if ($texto.Length -lt 12 -or $bytes -gt 72) { throw 'La clave debe tener al menos 12 caracteres y hasta 72 bytes UTF-8' }

$salida = $texto | docker run --rm -i httpd:2.4-alpine htpasswd -n -B -C 12 -i emporio
$hash = ($salida -join '').Trim() -replace '^emporio:', ''
if (-not $hash.StartsWith('$2y$')) { throw 'El hash no tiene el formato BCrypt esperado' }
$hash
```

Spring Security acepta hashes `$2a$`, `$2b$` y `$2y$`. Si no tienes Docker, genera el hash con cualquier herramienta BCrypt confiable y compruébalo con un login de prueba; no uses un hash inventado ni una contraseña en claro. Aplica el hash en MariaDB (ajusta el usuario si `ADMIN_USERNAME` no es `admin`; la aplicación lo guarda en minúsculas):

```sql
UPDATE app_users
SET password_hash = '$2y$12$...'
WHERE username = 'admin';

SELECT id, username, role, enabled, LEFT(password_hash, 7) AS prefijo
FROM app_users
WHERE username = 'admin';
```

Debe afectar exactamente una fila. Si `enabled` está en `0`, la cuenta no podrá entrar aunque la clave sea correcta; actívala solo si el negocio lo autoriza. Reinicia la aplicación para invalidar sesiones y bloqueos, entra con la clave temporal y cámbiala de inmediato desde **Mi cuenta** por una clave definitiva. Verifica `LOGIN_OK` y `CAMBIO_CLAVE` en `AUDIT`.

Si otro `ADMIN` aún puede entrar, la vía menos invasiva es crear una cuenta `ADMIN` nueva desde `/usuarios`, entrar con ella y desde ahí rotar la clave de la cuenta comprometida; si hay que deshabilitarla, se hace desde `/usuarios` con **Dar de baja** (la sesión abierta de esa cuenta se cierra en el acto) o, si la interfaz no responde, con un `UPDATE app_users SET enabled = 0` controlado. La actualización SQL directa del hash queda para cuando no hay ninguna sesión administrativa disponible.

Si no hay acceso SQL, la última alternativa es recrear el administrador con `Bootstrap`, sabiendo que **borra las cuentas**:

1. Respalda la base y la tabla de usuarios.
2. Detén la aplicación.
3. Guarda las cuentas y vacía la tabla:

   ```sql
   DROP TABLE IF EXISTS app_users_respaldo;
   CREATE TABLE app_users_respaldo AS SELECT * FROM app_users;
   DELETE FROM app_users;
   ```

4. Arranca con `ADMIN_USERNAME` y `ADMIN_PASSWORD` (mínimo 12 caracteres). `Bootstrap` crea el administrador solo si la tabla está vacía.
5. Entra, vuelve a crear las cuentas desde `/usuarios` o reinserta las filas de `app_users_respaldo` que no sean el administrador:

   ```sql
   -- Ajusta 'admin' si el administrador configurado tiene otro nombre.
   INSERT INTO app_users (username, display_name, password_hash, role, enabled)
   SELECT username, display_name, password_hash, role, enabled
   FROM app_users_respaldo
   WHERE username <> 'admin';
   ```

   No borres usuarios si aún puedes entrar: el historial guarda el nombre del actor como texto, pero las cuentas son necesarias para operar.

Si sospechas compromiso, no te quedes solo en la clave: bloquea la IP, revisa `app_users` por cuentas desconocidas, revisa `AUDIT` por `LOGIN_OK` y `CAMBIO_CLAVE` no reconocidos, revisa ventas/movimientos recientes y rota también las credenciales de MariaDB. `MARIADB_PASSWORD` y `MARIADB_ROOT_PASSWORD` solo se aplican al crear el volumen: para rotarlas hay que cambiar la clave en MariaDB (`ALTER USER`), actualizar `.env` y recrear la aplicación; el detalle está en `docs/DESPLIEGUE.md`.

## 6. Anexo: comandos rápidos

```powershell
# Estado del stack y salud
docker compose ps
docker compose logs --tail=200 app
curl.exe -s http://127.0.0.1:8080/actuator/health

# Entrar a MariaDB (Docker)
docker compose exec db sh -c 'MYSQL_PWD="$MARIADB_ROOT_PASSWORD" mariadb -u root emporio'

# Respaldo Docker
docker compose exec -T db sh -c 'MYSQL_PWD="$MARIADB_ROOT_PASSWORD" mariadb-dump -u root --single-transaction --routines --triggers --hex-blob --default-character-set=utf8mb4 --result-file=/tmp/emporio.sql --databases emporio'
docker compose cp db:/tmp/emporio.sql .\respaldos\emporio-manual.sql
docker compose exec -T db rm -f /tmp/emporio.sql

# Conteo de discrepancias
@'
SELECT COUNT(*) AS discrepancias
FROM (
  SELECT l.id FROM lots l LEFT JOIN movements m ON m.lot_id = l.id
  GROUP BY l.id, l.quantity HAVING l.quantity <> COALESCE(SUM(m.quantity), 0)
) d;
'@ | docker compose exec -T db sh -c 'MYSQL_PWD="$MARIADB_ROOT_PASSWORD" mariadb -u root emporio'

# Bloqueos de login recientes
docker compose logs --since 2h app | Select-String 'evento=(BLOQUEO|LOGIN_BLOQUEADO)'
```

## 7. Referencias

- `docker-compose.yml`, `docker/compose.prod.yml` y `scripts/docker.ps1`.
- `Escritorio/Emporio.ps1` y `Escritorio/Emporio.cs` (respaldo, arranque y parada).
- `Backend/src/main/java/cl/emporio/repository/ProductRepository.java` (`lockById`) y `Backend/src/main/java/cl/emporio/service/InventoryService.java` (`lockProduct`, `sell`, `cancelSale`, `adjust`, `audit`).
- `Backend/src/main/java/cl/emporio/model/Movement.java` y `Backend/src/main/resources/db/migration/`.
- `Backend/src/main/java/cl/emporio/security/LoginAttemptService.java` y `AuditoriaSeguridad.java`.
- `Backend/src/main/java/cl/emporio/api/ApiReconciliationService.java` y `ReportesService.java`.
- `docs/DESPLIEGUE.md`, `docs/SEGURIDAD.md`, `docs/OPERACION.md` y `docs/OBSERVABILIDAD.md`.
- ADR 0002 (bloqueo pesimista), ADR 0004 (Flyway) y ADR 0010 (observabilidad y conciliación).

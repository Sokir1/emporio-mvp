# Despliegue de Emporio con Docker

Esta guía levanta la web de Emporio (Spring Boot 3.5 + Thymeleaf + JPA + Flyway)
junto a MariaDB 11.4 con Docker Compose. No hace falta instalar Java, Maven ni
MariaDB en el equipo: la imagen compila el backend dentro del contenedor y la
base de datos vive en un volumen nombrado.

## Requisitos

- Docker Desktop (o Docker Engine con el plugin Compose v2) en ejecución.
- 4 GB de RAM libres y unos 3 GB de disco para imágenes y volumen.
- PowerShell 7 (`pwsh`) en Windows para el script de atajos.
- Puerto libre: 8080 por defecto (`APP_PORT` lo cambia).

Comprobación rápida:

```powershell
docker version
docker compose version
```

## Arranque

Sin configuración previa, `docker compose` usa credenciales de **desarrollo**
conocidas (ver [Variables](#variables)) para que el stack suba recién clonado:

```powershell
docker compose up -d --build
docker compose ps
```

Para usar claves propias, crea `.env` antes de arrancar:

```powershell
Copy-Item .env.example .env
# Edita .env y cambia ADMIN_PASSWORD, MARIADB_PASSWORD y MARIADB_ROOT_PASSWORD.
.\scripts\docker.ps1 up
.\scripts\docker.ps1 health
```

La primera vez tarda varios minutos porque descarga la imagen de Maven y las
dependencias del `pom.xml`. Cuando `health` termina con
`OK db=healthy app=healthy ... -> 200`, abre **http://127.0.0.1:8080** e inicia
sesión con `ADMIN_USERNAME` y `ADMIN_PASSWORD` (el usuario se crea solo la
primera vez, cuando la tabla `app_users` está vacía).

Si PowerShell bloquea el script:

```powershell
pwsh -ExecutionPolicy Bypass -File .\scripts\docker.ps1 up
```

Para detener sin borrar datos:

```powershell
.\scripts\docker.ps1 down
```

## Cómo está armado

- `Backend/Dockerfile` es multi-stage: compila con
  `maven:3.9-eclipse-temurin-21` y ejecuta con `eclipse-temurin:21-jre-alpine`
  como usuario `emporio` (no root). La capa de dependencias se cachea a partir
  del `pom.xml`, así que solo la primera construcción descarga Maven Central.
- **El contexto de build es la raíz del repositorio**, no `Backend/`. El
  `pom.xml` declara `../Frontend` como recurso y esa ruta relativa debe existir
  dentro de la imagen. Por eso `docker-compose.yml` usa
  `context: .` y `dockerfile: Backend/Dockerfile`.
- El `pom.xml` fija Java 21 tanto para compilar como para ejecutar.
- La aplicación incluye Spring Boot Actuator: el `HEALTHCHECK` consulta
  `/actuator/health`, que es público y responde 200 con `{"status":"UP"}`.
  La imagen fija
  `JAVA_TOOL_OPTIONS=-XX:MaxRAMPercentage=35.0 -XX:InitialRAMPercentage=10.0 -XX:MaxMetaspaceSize=160m -XX:ReservedCodeCacheSize=64m`
  para que la JVM respete el límite de memoria del contenedor y deje margen
  para lo que no es heap (ver «Límites de recursos y logs»).
- MariaDB no publica puertos al anfitrión: solo la aplicación, dentro de la red
  interna de Compose, puede conectarse al puerto 3306.
- Los datos persisten en el volumen `emporio_db-data`. `down` lo conserva;
  `reset` lo elimina.

## Variables

Todas se leen desde `.env` (copia de `.env.example`). `.env` está ignorado por
Git y no debe subirse al repositorio. Si `.env` no existe, el compose de
desarrollo aplica los valores de la columna «Desarrollo»; el override de
producción exige las tres claves secretas y falla si no están definidas.

| Variable | Obligatoria en producción | Desarrollo por defecto | Para qué |
| --- | --- | --- | --- |
| `APP_PORT` | No | `8080` | Puerto publicado en el anfitrión hacia la web. |
| `APP_BIND` | No | `127.0.0.1` | Interfaz del anfitrión donde se publica la web. Solo loopback por defecto; `0.0.0.0` la expone a la LAN (ver [Puertos](#puertos)). |
| `ADMIN_USERNAME` | No | `admin` | Usuario administrador inicial. |
| `ADMIN_PASSWORD` | Sí | `emporio_admin_dev` (solo desarrollo) | Clave del primer administrador. Entre 12 y 72 bytes. |
| `MARIADB_USER` | No | `emporio_app` | Usuario de la aplicación en MariaDB. |
| `MARIADB_PASSWORD` | Sí | `emporio_app_dev` (solo desarrollo) | Clave de ese usuario. La aplicación la recibe como `DB_PASSWORD`. |
| `MARIADB_ROOT_PASSWORD` | Sí | `emporio_root_dev` (solo desarrollo) | Clave de root de MariaDB. Solo para administración, respaldos y restauración. |
| `JAVA_OPTS` | No | `-XX:+ExitOnOutOfMemoryError` | Opciones extra de la JVM que no dependen del tamaño. El heap (35 %) y los topes de Metaspace y code cache los fija `JAVA_TOOL_OPTIONS` en la imagen; no repitas `-XX:MaxRAMPercentage` aquí, porque la línea de comandos gana y el límite del contenedor dejaría de respetarse. |

La aplicación también lee `DB_URL`, `DB_USER` y `DB_PASSWORD`, pero Compose los
fija de forma coherente con MariaDB: `DB_URL=jdbc:mariadb://db:3306/emporio`,
`DB_USER=${MARIADB_USER}` y `DB_PASSWORD=${MARIADB_PASSWORD}`. No los dupliques
en `.env`.

`ADMIN_PASSWORD` **solo se usa al crear el primer administrador**. Si el volumen
ya existe, cambiar esa variable no cambia la clave: ver
[rotación de la clave](#rotación-de-admin_password).

`MARIADB_PASSWORD` y `MARIADB_ROOT_PASSWORD` se aplican **solo al crear el
volumen**. Si las cambias con `emporio_db-data` ya inicializado, la aplicación
recibirá una clave que MariaDB no conoce y el login fallará con *Access denied*:
recupera la clave anterior o recrea la base con `.\scripts\docker.ps1 reset`.

## Puertos

| Puerto | Dónde | Uso |
| --- | --- | --- |
| `APP_BIND`:`APP_PORT` (`127.0.0.1`:8080 por defecto) | Anfitrión → contenedor `app:8080` | Interfaz web. Es el único puerto publicado y por defecto escucha solo en loopback. |
| 3306 | Red interna de Compose | MariaDB, accesible solo desde el contenedor `app` o con `docker compose exec`. |

La web también escucha solo en loopback por defecto: `docker compose up` no la
publica en la LAN recién clonado. Para exponerla a propósito (por ejemplo, para
probar desde un celular del mismo Wi-Fi), pon `APP_BIND=0.0.0.0` en `.env` y
recrea el servicio con `docker compose up -d app`. No lo dejes así en un equipo
compartido sin TLS ni cortafuegos; si hay un proxy inverso en el mismo equipo,
mantén `127.0.0.1` y deja que el proxy escuche en la interfaz pública (ver
[Producción](#producción)).

En producción no abras 3306 en el cortafuegos. Para administrar la base usa
`.\scripts\docker.ps1 psql` o un túnel SSH.

## Datos de demostración

El administrador se crea automáticamente al primer arranque. Para cargar
productos, ubicaciones, proveedores, lotes y movimientos de ejemplo:

```powershell
.\scripts\docker.ps1 seed
```

El archivo `docker/demo/seed.sql` es idempotente: se puede ejecutar varias veces
sin duplicar registros. No crea ventas ni usuarios adicionales; esos se generan
desde la interfaz. Después de sembrar, recarga el catálogo y el panel.

También puedes abrir el cliente de MariaDB dentro del contenedor:

```powershell
.\scripts\docker.ps1 psql
```

```sql
SELECT sku, name FROM products;
SELECT COUNT(*) FROM sales;
exit
```

## Operación diaria

```powershell
.\scripts\docker.ps1 up       # construye si hace falta y levanta en segundo plano
.\scripts\docker.ps1 health   # espera healthy, comprueba /login y devuelve código 200
.\scripts\docker.ps1 logs     # sigue los logs; `logs app` o `logs db` filtra
.\scripts\docker.ps1 psql     # cliente MariaDB dentro del contenedor db
.\scripts\docker.ps1 down     # detiene sin borrar el volumen
.\scripts\docker.ps1 reset    # pide confirmación y borra también el volumen
```

Comandos equivalentes sin el script:

```powershell
docker compose config --quiet
docker compose up -d --build
docker compose ps
docker compose logs -f app
docker compose down
docker compose down -v   # destructivo: borra la base
```

### Comprobar que Flyway aplicó el esquema

```powershell
docker compose logs app | Select-String 'Flyway|Migrating|Successfully applied'
```

Debes ver las migraciones `V1__inventario.sql`, `V2__indices_y_paginacion.sql` y `V3__constraints_y_indices.sql` y un mensaje de esquema al día. Si
la aplicación no arranca, `docker compose logs app` muestra el error real.

Flyway emite un `WARN` del tipo *Flyway upgrade recommended: MariaDB 11.4 is
newer than this version of Flyway* porque la versión incluida en Spring Boot
3.5.6 certifica hasta MariaDB 11.2. Es un aviso, no un error: la migración se
aplica igual y el esquema queda en la versión 1.

## Respaldo y restauración

### Respaldo lógico (recomendado para el día a día)

```powershell
New-Item -ItemType Directory -Force respaldos | Out-Null
docker compose exec -T db sh -c 'MYSQL_PWD="$MARIADB_ROOT_PASSWORD" mariadb-dump -u root --single-transaction --routines --triggers --result-file=/tmp/emporio.sql emporio'
docker compose cp db:/tmp/emporio.sql .\respaldos\emporio.sql
docker compose exec -T db rm -f /tmp/emporio.sql
```

Restauración (detén la aplicación para evitar escrituras durante el proceso):

```powershell
docker compose stop app
docker compose cp .\respaldos\emporio.sql db:/tmp/emporio-restaurar.sql
docker compose exec -T db sh -c 'MYSQL_PWD="$MARIADB_ROOT_PASSWORD" mariadb -u root --database=emporio < /tmp/emporio-restaurar.sql'
docker compose start app
```

### Copia exacta del volumen

Útil para migrar de máquina o conservar una foto completa. Detén el stack para
que MariaDB no esté escribiendo:

```powershell
docker compose stop
New-Item -ItemType Directory -Force respaldos | Out-Null
docker run --rm -v emporio_db-data:/datos:ro -v "${PWD}\respaldos:/respaldo" alpine:3.20 tar czf /respaldo/emporio-volumen.tar.gz -C /datos .
docker compose start
```

Restauración del volumen:

```powershell
docker compose down
docker volume rm emporio_db-data
docker volume create emporio_db-data
docker run --rm -v emporio_db-data:/datos -v "${PWD}\respaldos:/respaldo" alpine:3.20 tar xzf /respaldo/emporio-volumen.tar.gz -C /datos
docker compose up -d
```

El volumen se llama `emporio_db-data` porque el proyecto Compose se llama
`emporio`. Compruébalo con `docker volume ls` si cambiaste ese nombre.

## Producción

El compose incluido sirve para una red privada, pero una instalación expuesta a
Internet necesita las medidas siguientes.

### TLS con un proxy inverso

No publiques la aplicación directamente. El repositorio incluye
`docker/compose.prod.yml`, que ata la aplicación solo a loopback, activa las
cabeceras de proxy y la cookie `Secure`, aplica límites de memoria y CPU y
**exige** `MARIADB_PASSWORD`, `MARIADB_ROOT_PASSWORD` y `ADMIN_PASSWORD` en
`.env` (sin ellas el comando falla antes de construir nada):

```powershell
Copy-Item .env.example .env
# Completa las tres claves secretas con valores reales.
docker compose -f docker-compose.yml -f docker/compose.prod.yml up -d --build
```

Ese override exige HTTPS: sin proxy TLS, la cookie `Secure` impide iniciar
sesión por HTTP. Para una prueba local sin TLS, usa solo `docker-compose.yml`.

Ejemplo con Caddy (certificado automático):

```caddyfile
emporio.example.cl {
    encode zstd gzip
    reverse_proxy 127.0.0.1:8080
}
```

Con Nginx, reenvía `Host`, `X-Forwarded-Proto` y `X-Forwarded-For`, y fuerza
HTTPS. `SERVER_FORWARD_HEADERS_STRATEGY=framework` y la cookie `Secure` hacen que
Spring genere redirecciones y sesiones correctas detrás del proxy.

### No exponer MariaDB

- El compose no publica el puerto 3306; no agregues `ports` al servicio `db`.
- En el cortafuegos, permite solo 443 (y 22 por SSH si administras el servidor).
- Para consultas puntuales usa `docker compose exec db ...` o un túnel SSH; no
  abras MariaDB a Internet.
- Rota `MARIADB_PASSWORD` y `MARIADB_ROOT_PASSWORD` y guarda `.env` con permisos
  restringidos (por ejemplo, solo el usuario que administra Docker).

### Rotación de `ADMIN_PASSWORD`

`ADMIN_PASSWORD` no se relee en cada arranque: `Bootstrap` solo crea el usuario
cuando no existe ninguno. Para rotar la clave con la aplicación en marcha:

1. Inicia sesión como administrador y entra a **Mi cuenta**.
2. Cambia la clave con la actual. La sesión se cierra y se debe volver a entrar.
3. No cambies solo `ADMIN_PASSWORD` en `.env`: no tiene efecto sobre un usuario
   ya creado.

Si se perdió la clave y no hay otro administrador, con respaldo previo:

```sql
-- Solo si la tabla app_users quedará vacía; Bootstrap recrea el admin al arrancar.
DELETE FROM app_users;
```

```powershell
docker compose restart app
```

Las ventas y movimientos guardan el nombre del usuario como texto (`actor`), así
que el historial no se rompe. No borres usuarios si aún puedes entrar por
**Mi cuenta**.

En el paquete portable de Windows (`Escritorio`), la clave inicial y las
credenciales de MariaDB quedan en `datos\CREDENCIALES.txt`, que se crea una sola
vez con ACL del usuario que instaló; el detalle está en
[ESCRITORIO.md](ESCRITORIO.md).

### Límites de recursos y logs

El stack de desarrollo ya limita `app` a `mem_limit: 512m`. Puedes ajustar el
resto según el hardware; en Compose (sin Swarm) usa `mem_limit` y `cpus`:

```yaml
services:
  app:
    mem_limit: 512m
    cpus: 1.0
    logging:
      driver: json-file
      options: { max-size: "10m", max-file: "3" }
  db:
    mem_limit: 1g
    cpus: 1.0
    logging:
      driver: json-file
      options: { max-size: "10m", max-file: "3" }
```

Con `JAVA_TOOL_OPTIONS` al 35 % de la memoria del contenedor, 512 MB dejan unos
179 MB para el heap y el resto queda para Metaspace, code cache, pilas de hilos y
estructuras del recolector. En el smoke de RC1 (MariaDB 11.4 + Compose) el
contenedor `app` midió **388 MiB de RSS** con tráfico autenticado (76 % del
límite) y **429,9 MiB** bajo una carga sostenida de **50 req/s** (84 % del
límite); con el 70 % anterior medía **505 MiB (98 %)** y cualquier ráfaga lo
habría llevado al OOM kill. No bajes el `mem_limit` de la aplicación por debajo
de 512 MB ni subas el heap sin contar el ~140 MB que ocupan Metaspace y code
cache. Programa respaldos automáticos y prueba la restauración antes de depender
de ellos.

## Problemas frecuentes

| Síntoma | Causa y solución |
| --- | --- |
| `No hay .env: se usan las credenciales de desarrollo...` | Es un aviso, no un error. Crea `.env` con `Copy-Item .env.example .env` y completa las claves. |
| `ADMIN_PASSWORD es obligatoria` / `Define ADMIN_PASSWORD` | La variable no está definida o quedó vacía al construir el stack. |
| La aplicación falla con *Access denied* hacia MariaDB | Cambiaste `MARIADB_PASSWORD` con el volumen ya creado. Restaura la clave anterior o ejecuta `.\scripts\docker.ps1 reset` (borra los datos). |
| El puerto 8080 está ocupado | Cambia `APP_PORT` en `.env` y vuelve a `up`. |
| La web no responde desde el anfitrión | Comprueba que `APP_HOST=0.0.0.0` siga en `docker-compose.yml`; con `127.0.0.1` dentro del contenedor el puerto publicado no llega. |
| Falla el build por no encontrar `../Frontend` | Se está usando `Backend/` como contexto. Usa `docker compose build` desde la raíz o `-f Backend/Dockerfile .`. |
| `health` sigue en `starting` | La primera compilación/arranque puede tardar; revisa `.\scripts\docker.ps1 logs app`. |
| La base tiene datos pero el admin no entra | El volumen ya existía: `ADMIN_PASSWORD` no rota la clave. Usa **Mi cuenta** o el procedimiento de recuperación. |

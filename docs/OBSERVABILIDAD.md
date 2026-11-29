# Observabilidad de Emporio

Guía de la stack Prometheus + Grafana, de las métricas que publica el backend y
de los logs correlacionados. Complementa [OPERACION.md](OPERACION.md), que cubre
el arranque general y los healthchecks, y [DESPLIEGUE.md](DESPLIEGUE.md) para la
puesta en producción.

Todo lo descrito aquí está versionado en el repositorio:

| Ruta | Qué contiene |
|---|---|
| `docker/observability/prometheus.yml` | Scrape de `/actuator/prometheus` con Basic auth y auto-monitoreo de Prometheus |
| `docker/observability/grafana/provisioning/datasources/prometheus.yml` | Datasource provisionada con UID `prometheus` |
| `docker/observability/grafana/provisioning/dashboards/dashboards.yml` | Carga automática de dashboards desde el repositorio |
| `docker/observability/grafana/dashboards/emporio-inventario.json` | Dashboard JVM, HTTP y negocio |
| `docker-compose.yml` | Servicios `prometheus` y `grafana` bajo el perfil `observability` |

## 1. Levantar la stack

El perfil `observability` es **opcional**: el comando de siempre sigue levantando
solo la aplicación y MariaDB.

```bash
# Stack liviano: aplicación + MariaDB, sin Prometheus ni Grafana
docker compose up -d --build

# Stack completo: agrega Prometheus y Grafana
docker compose --profile observability up -d --build

docker compose --profile observability ps
docker compose --profile observability logs -f prometheus grafana
```

| Servicio | URL local | Credenciales |
|---|---|---|
| Grafana | <http://127.0.0.1:3000> | `GRAFANA_ADMIN_USER` / `GRAFANA_ADMIN_PASSWORD` (por defecto `admin` / `emporio_grafana_dev`) |
| Prometheus | <http://127.0.0.1:9090> | Sin autenticación, solo loopback |
| Actuator | <http://127.0.0.1:8080/actuator/health> | Público solo el estado; el resto exige ADMIN |

Los puertos son configurables sin editar el compose:

```powershell
$env:GRAFANA_PORT="3001"
$env:PROMETHEUS_PORT="9091"
$env:OBSERVABILITY_BIND="0.0.0.0"   # solo si hay un proxy con TLS delante
docker compose --profile observability up -d
```

Por defecto Prometheus y Grafana publican en `127.0.0.1` (`OBSERVABILITY_BIND`),
igual que la aplicación. No los expongas directamente a Internet: el scrape usa
HTTP Basic y Grafana autentica con usuario/contraseña, pero ninguno de los dos
termina TLS.

### Credenciales del scrape

`/actuator/prometheus` exige un usuario con rol `ADMIN` y HTTP Basic (lo define
`ActuatorSecurityConfig`, sin tocar `SecurityConfig`). Prometheus no guarda esas
credenciales en el YAML:

1. `docker-compose.yml` toma `ADMIN_USERNAME` y `ADMIN_PASSWORD` (o sus valores
   de desarrollo `admin` / `emporio_admin_dev`) y los monta como archivos de
   solo lectura en `/etc/prometheus/actuator-user` y
   `/etc/prometheus/actuator-password`.
2. `prometheus.yml` los referencia con `username_file` y `password_file`.
   Prometheus lee ambos archivos en cada scrape, así que rotar la contraseña
   solo requiere recrear el contenedor de Prometheus.

El usuario debe existir en la tabla de usuarios y tener rol `ADMIN`; no hay
usuario técnico separado de métricas. Si se crea un usuario dedicado para el
scrape, hay que ajustar `ADMIN_USERNAME` o el archivo `actuator-user` del
compose para que coincida.

> **Ojo con la rotación:** `ADMIN_PASSWORD` es la contraseña de arranque, no una
> fuente de verdad permanente. Si el administrador la cambia desde “Mi cuenta”,
> Prometheus seguirá enviando la clave anterior y el scrape responderá 401.
> Para un despliegue real, crea un usuario ADMIN dedicado a métricas y define
> `ADMIN_USERNAME`/`ADMIN_PASSWORD` con sus credenciales en el entorno (la
> aplicación no lo recrea si ya existen usuarios). Tras rotar la clave, recrea
> el contenedor de Prometheus para que vuelva a leer los archivos.

### Persistencia y retención

- `prometheus-data` conserva la base TSDB; `grafana-data` conserva usuarios,
  preferencias y estado de Grafana.
- `docker compose down` mantiene los volúmenes; `docker compose down -v` los
  borra (incluida la base de Emporio).
- Prometheus retiene 15 días (`--storage.tsdb.retention.time=15d`) y scrapea
  cada 15 segundos.
- Cambiar dashboards o provisioning no requiere reconstruir imágenes: son bind
  mounts de `docker/observability/` y Grafana recarga los dashboards cada 30 s.

## 2. Endpoints de Actuator

La configuración está en `Backend/src/main/resources/application.properties` y
la autorización en `Backend/src/main/java/cl/emporio/config/ActuatorSecurityConfig.java`.

| Endpoint | Autorización | Uso |
|---|---|---|
| `GET /actuator/health` | Público (solo `status`); ADMIN ve detalles | Healthcheck de Docker/K8s |
| `GET /actuator/health/liveness` | Público | Proceso vivo |
| `GET /actuator/health/readiness` | Público | Listo para recibir tráfico |
| `GET /actuator/info` | ADMIN por HTTP Basic | `info.app.*` y `build` de Maven |
| `GET /actuator/metrics` | ADMIN por HTTP Basic | Catálogo de métricas Micrometer |
| `GET /actuator/metrics/{nombre}` | ADMIN por HTTP Basic | Detalle de una métrica |
| `GET /actuator/prometheus` | ADMIN por HTTP Basic | Scrape en formato Prometheus |

Comprobación manual:

```bash
curl -s http://127.0.0.1:8080/actuator/health
# {"status":"UP"}

curl -s -u admin:emporio_admin_dev http://127.0.0.1:8080/actuator/prometheus \
  | grep -E '^(emporio_|http_server_requests_seconds_count|jvm_memory_used_bytes)'
```

No se exponen `shutdown`, `env`, `heapdump` ni `threaddump`. El detalle de
`health` queda reservado a ADMIN para no filtrar topología ni el estado de la
base a un anónimo.

## 3. Métricas

Todas las series llevan `application="emporio"` por
`management.metrics.tags.application=emporio`. Los dashboards filtran por esa
etiqueta para no mezclar instancias si en el futuro hay más de una.

### 3.1 Métricas de negocio

`MetricasInventario` registra los contadores desde el arranque (aunque todavía
estén en cero) y el gauge se calcula en cada scrape.

| Micrometer | Prometheus | Tipo | Qué mide |
|---|---|---|---|
| `emporio.ventas.creadas` | `emporio_ventas_creadas_total` | Counter | Ventas guardadas en `InventoryService.sell(...)` |
| `emporio.ventas.anuladas` | `emporio_ventas_anuladas_total` | Counter | Anulaciones en `InventoryService.cancelSale(...)` |
| `emporio.lotes.recibidos` | `emporio_lotes_recibidos_total` | Counter | Recepciones en `InventoryService.receive(...)` |
| `emporio.stock.lotes_aptos` | `emporio_stock_lotes_aptos` | Gauge | Lotes con stock, calidad `APTO` y sin vencer (misma regla FEFO que `InventoryService.available`) |
| `emporio.seguridad.bloqueos_login` | `emporio_seguridad_bloqueos_login_total` | Counter | Bloqueos temporales nuevos por intentos fallidos de login |

El contador de bloqueos vive en `AuditoriaSeguridad.bloqueo(...)`, que se ejecuta
una sola vez cuando el limitador recién bloquea la cuenta. Los reintentos
mientras la cuenta sigue bloqueada se auditan como `LOGIN_BLOQUEADO` pero no
vuelven a incrementar el contador. No está en `MetricasInventario` porque esa
clase es exclusivamente de inventario; mezclar seguridad ahí dificultaría
encontrar el origen del dato.

El gauge devuelve `NaN` si la base no responde, en vez de romper el scrape
completo: Prometheus marca la serie como no disponible y el resto de métricas
sigue llegando.

### 3.2 Métricas HTTP

Micrometer publica automáticamente:

- `http_server_requests_seconds_count{method,uri,status,outcome,...}`.
- `http_server_requests_seconds_sum`.
- `http_server_requests_seconds_bucket{le=...}` porque
  `management.metrics.distribution.percentiles-histogram.http.server.requests=true`
  está habilitado.

El label `uri` usa el patrón de la ruta (`/ventas/{id}`), no la URL concreta, así
que la cardinalidad queda acotada. El histograma permite calcular p50/p95/p99
con `histogram_quantile()`.

### 3.3 Métricas de JVM, proceso y pool

También se publican sin configuración adicional:

| Serie | Para qué |
|---|---|
| `jvm_memory_used_bytes{area="heap",id="..."}` / `jvm_memory_max_bytes` | Presión de memoria y configuración de la JVM |
| `jvm_gc_pause_seconds_count` / `_sum` / `_bucket` | Frecuencia, duración media y p95 de las pausas GC |
| `jvm_threads_live_threads` / `jvm_threads_peak_threads` | Fugas de hilos o picos anómalos |
| `jvm_classes_loaded_classes` | Clases cargadas |
| `process_uptime_seconds` | Reinicios inesperados |
| `system_cpu_usage` / `process_cpu_usage` | Consumo de CPU |
| `hikaricp_connections_active` / `_idle` / `_pending` / `_timeout_total` | Pool de conexiones a MariaDB |

### 3.4 Consultas PromQL de referencia

```promql
# Ventas por minuto
sum(rate(emporio_ventas_creadas_total{application="emporio"}[5m])) * 60

# Anulaciones por hora
sum(increase(emporio_ventas_anuladas_total{application="emporio"}[1h]))

# Latencia p95 por ruta (excluye los scrapes de actuator)
histogram_quantile(0.95,
  sum by (uri, le) (
    rate(http_server_requests_seconds_bucket{application="emporio", uri!~"/actuator/.*"}[5m])
  )
)

# Proporción de 5xx
100 * (
  sum(rate(http_server_requests_seconds_count{application="emporio", status=~"5.."}[5m]))
  /
  clamp_min(sum(rate(http_server_requests_seconds_count{application="emporio"}[5m])), 0.000001)
)

# Pausas GC p95
histogram_quantile(0.95,
  sum by (le) (rate(jvm_gc_pause_seconds_bucket{application="emporio"}[5m]))
)

# Bloqueos de login por hora
sum(increase(emporio_seguridad_bloqueos_login_total{application="emporio"}[1h]))
```

## 4. Dashboard de Grafana

El dashboard `emporio-inventario.json` se provisiona automáticamente en la
carpeta **Emporio** y queda fijado como home de Grafana. Tiene tres bloques:

| Bloque | Paneles |
|---|---|
| JVM y proceso | Heap usada/máxima, presión de heap, pausas GC p95/media, pausas GC por causa, hilos, uptime |
| HTTP | Latencia p50/p95 por ruta, peticiones por código de estado, proporción de 5xx, p95 global, peticiones por segundo |
| Negocio | Ventas y anulaciones por minuto, lotes recibidos y bloqueos de login por hora, lotes aptos, acumulados de bloqueos y recepciones |

Cómo abrirlo:

1. `docker compose --profile observability up -d`.
2. Entrar a <http://127.0.0.1:3000>.
3. Menú **Dashboards → Emporio → Emporio · Inventario y operación**. Si no
   aparece, revisar `docker compose logs grafana` y que el volumen de
   provisioning apunte a `docker/observability/grafana/provisioning`.
4. Para modificar paneles, editar el JSON y confirmarlo en el repositorio:
   `allowUiUpdates: false` evita que un cambio hecho solo en la UI se pierda o
   quede sin revisar. Grafana recarga el archivo en 30 s.

El datasource se llama `Prometheus` y su UID es `prometheus`, que es el que
referencian todos los paneles. La URL es `http://prometheus:9090` (red interna
de Compose), no `localhost`.

Umbrales sugeridos para operar:

- p95 HTTP > 500 ms durante 10 minutos: investigar consultas o bloqueo de fila.
- 5xx > 1 % durante 10 minutos: revisar logs con el `requestId` y la traza del
  error en `ErrorLoggingAdvice`.
- Heap > 90 % o pausas GC p95 > 200 ms: revisar tamaño de la JVM y el volumen de
  ventas.
- `emporio_stock_lotes_aptos` en 0 con ventas activas: revisar calidad o
  vencimientos; el gauge es la misma definición FEFO que usa la venta.
- Bloqueos de login > 0: revisar `AUDIT` y la IP de origen; puede ser un ataque
  de fuerza bruta o un usuario con la clave vencida.

## 5. Logs correlacionados

Formato de consola (`logging.pattern.console` en `application.properties`):

```text
2026-11-29 18:20:11.123 INFO  [9f2c1a7b4e5d4c8f] [admin] emporio.acceso - metodo=GET ruta=/productos status=200 duracion_ms=42 requestId=9f2c1a7b4e5d4c8f usuario=admin
```

| Campo | Origen |
|---|---|
| `requestId` | `CorrelationIdFilter`; se toma de `X-Request-Id` si cumple `[A-Za-z0-9_-]{8,64}` o se genera |
| `usuario` | `UsuarioMdcFilter`; usuario autenticado, `anonimo` si no hay sesión |
| `metodo`, `ruta`, `status`, `duracion_ms` | `AccessLogFilter`; una línea por petición, sin query string ni cuerpos |
| Eventos de seguridad | Logger `AUDIT` de `AuditoriaSeguridad`, con `evento=LOGIN_OK|LOGIN_FALLIDO|BLOQUEO|...` |

Reglas de correlación:

- `X-Request-Id` se devuelve en la respuesta incluso en 401/403/500.
- `CorrelationIdFilter` corre antes de Spring Security (orden
  `HIGHEST_PRECEDENCE`) y limpia el MDC en `finally`; `UsuarioMdcFilter` corre
  después de la cadena de seguridad y limpia `usuario` al salir.
- Los hilos de Tomcat se reutilizan: la limpieza evita que una petición herede
  el identificador de otra.
- Un proxy inverso debe propagar `X-Request-Id`; si lo reescribe, se pierde la
  correlación entre el borde y la aplicación.

Para seguir una petición:

```bash
docker compose logs app | grep '9f2c1a7b4e5d4c8f'
```

```powershell
docker compose logs app | Select-String '9f2c1a7b4e5d4c8f'
```

`AccessLogFilter` registra a nivel `INFO` solo status ≥ 400; los 2xx/3xx quedan
en `DEBUG` para no inundar producción. La auditoría de seguridad es independiente
y siempre escribe en el logger `AUDIT`.

## 6. Diagnóstico rápido

| Síntoma | Causa probable | Qué revisar |
|---|---|---|
| Prometheus no arranca | YAML inválido o `password_file` ausente | `docker compose logs prometheus`; `docker compose --profile observability config` |
| Target `emporio` en estado `DOWN` | App caída, DNS, puerto o credenciales | `http://localhost:9090/targets`; `/actuator/prometheus` con `curl -u` |
| Scrape responde 401 | `ADMIN_PASSWORD` distinto entre app y config, usuario sin rol ADMIN o `username` desactualizado | `docker compose config`, fila del usuario en la base, `ActuatorSecurityConfig` |
| Dashboard sin datos | Serie aún sin eventos, rango de tiempo equivocado o datasource mal provisionada | `/targets`, `emporio_ventas_creadas_total` en Prometheus, logs de Grafana |
| `emporio_seguridad_bloqueos_login_total` no aparece | Ningún bloqueo desde el arranque | Provocar 5 fallos seguidos y revisar `AUDIT` |
| `emporio_stock_lotes_aptos` es `NaN` | La base no respondió al calcular el gauge | `emporio_stock_lotes_aptos` en `/actuator/prometheus`; logs de la app |
| Puerto 3000/9090 ocupado | Otro proceso local | `GRAFANA_PORT` / `PROMETHEUS_PORT` al levantar |
| Prometheus no ve la app al usar otro compose | El target es `app:8080`, nombre del servicio en esta red | Red interna de Compose y `depends_on` |

Si Prometheus y Grafana se despliegan fuera de este compose, el target debe
apuntar al host y puerto reales de la aplicación, y el archivo de contraseña
debe contener la clave de un usuario ADMIN. No reutilices un usuario personal
para el scrape: crea uno dedicado con rol ADMIN y rota la clave como cualquier
otra credencial.

## 7. Qué no cubre esta stack

- No hay trazas distribuidas (OpenTelemetry): el `requestId` correlaciona logs,
  no propaga contexto entre procesos.
- No hay Alertmanager ni reglas de alerta versionadas; los umbrales de la
  sección 4 son recomendaciones para configurar alertas en el entorno real.
- Las métricas de negocio miden eventos guardados, no intenciones: si una venta
  falla y se reintenta, el contador solo sube cuando la transacción confirma.
- El dashboard y las credenciales del perfil `observability` son para operación
  local/LAN; para producción se espera un proxy con TLS y secretos del
  orquestador en lugar de valores por defecto.

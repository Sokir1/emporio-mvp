# Operación y observabilidad de Emporio

Guía para levantar, monitorear y diagnosticar el backend Spring Boot del Emporio.
Todo lo descrito aquí existe en el código de `Backend/`; las métricas que todavía
dependen de la tarea de dominio están marcadas explícitamente como **pendientes**.

## 1. Arranque y configuración

La aplicación se ejecuta contra MariaDB con las variables ya conocidas:

```powershell
$env:DB_URL="jdbc:mariadb://127.0.0.1:3307/emporio"
$env:DB_USER="emporio_app"
$env:DB_PASSWORD="..."
$env:ADMIN_PASSWORD="..."   # mínimo 12 caracteres; solo se usa si no hay usuarios
.\mvnw.cmd -B -ntp -f Backend/pom.xml spring-boot:run
```

Los parámetros de operación viven en `Backend/src/main/resources/application.properties`:

| Propiedad | Valor | Para qué |
|---|---|---|
| `management.endpoints.web.exposure.include` | `health,info,metrics,prometheus` | Solo se publican esos endpoints de actuator |
| `management.endpoint.health.show-details` | `when-authorized` | Un anónimo ve solo `{"status":"UP"}` |
| `management.endpoint.health.roles` | `ROLE_ADMIN` | Spring Security expone el rol ADMIN como `ROLE_ADMIN` |
| `management.endpoint.health.probes.enabled` | `true` | Habilita `liveness` y `readiness` |
| `management.metrics.tags.application` | `emporio` | Tag común en todas las métricas |
| `logging.pattern.console` | incluye `%X{requestId}` y `%X{usuario}` | Correlación en cada línea |
| `logging.level.cl.emporio` | `INFO` | Nivel de la aplicación |
| `logging.level.org.hibernate.SQL` | `WARN` | Evita el ruido de SQL en producción |
| `server.shutdown` / `spring.lifecycle...` | `graceful` / `20s` | Apagado ordenado |
| `server.compression.enabled` | `true` | Compresión con los tipos por defecto |

## 2. Endpoints de actuator y quién puede entrar

La cadena de seguridad de actuator está en
`Backend/src/main/java/cl/emporio/config/ActuatorSecurityConfig.java` y se evalúa
antes que la cadena general, sin modificar `SecurityConfig`. Es intencional:

| Endpoint | Autenticación | Qué devuelve |
|---|---|---|
| `GET /actuator/health` | Público | Solo `{"status":"UP"}`; con ADMIN ve detalles de componentes |
| `GET /actuator/health/liveness` | Público | Estado de vida del proceso (para K8s) |
| `GET /actuator/health/readiness` | Público | Estado para recibir tráfico (para K8s) |
| `GET /actuator/info` | ADMIN (HTTP Basic) | `info.app.*` y `build` si Maven generó `build-info` |
| `GET /actuator/metrics` | ADMIN (HTTP Basic) | Lista de métricas disponibles |
| `GET /actuator/metrics/{nombre}` | ADMIN (HTTP Basic) | Detalle de una métrica |
| `GET /actuator/prometheus` | ADMIN (HTTP Basic) | Formato de texto para Prometheus |
| Cualquier otro endpoint | No expuesto | Responde 404 |

`health` es el único endpoint público y solo entrega el estado, nunca detalles de
la base ni del disco. `info`, `metrics` y `prometheus` no se exponen sin
autenticación porque revelan topología, versiones y volúmenes de operación.
HTTP Basic se habilita únicamente para esta cadena, de modo que un scraper pueda
autenticarse sin sesión ni CSRF. **Usá siempre TLS delante de la aplicación**:
Basic viaja en la cabecera `Authorization`.

```bash
# Estado público (sirve para Docker/K8s)
curl -s http://127.0.0.1:8080/actuator/health
# {"status":"UP"}

# Detalle con un usuario ADMIN (Basic)
curl -s -u "$ADMIN_USER:$ADMIN_PASSWORD" http://127.0.0.1:8080/actuator/health

# Info y métricas
curl -s -u "$ADMIN_USER:$ADMIN_PASSWORD" http://127.0.0.1:8080/actuator/info
curl -s -u "$ADMIN_USER:$ADMIN_PASSWORD" http://127.0.0.1:8080/actuator/prometheus | grep '^emporio_'
```

El usuario debe existir en la tabla de usuarios de Emporio y tener rol `ADMIN`.
No hay usuario técnico separado para métricas: si se necesita uno, se crea desde
`/usuarios` y se rota su contraseña como cualquier credencial.

## 3. Métricas de negocio

`MetricasInventario` (`Backend/src/main/java/cl/emporio/service/metricas/`) registra
desde el arranque:

| Métrica Micrometer | Nombre en Prometheus | Tipo | Significado |
|---|---|---|---|
| `emporio.ventas.creadas` | `emporio_ventas_creadas_total` | Counter | Ventas registradas |
| `emporio.ventas.anuladas` | `emporio_ventas_anuladas_total` | Counter | Ventas anuladas |
| `emporio.lotes.recibidos` | `emporio_lotes_recibidos_total` | Counter | Lotes recibidos |
| `emporio.stock.lotes_aptos` | `emporio_stock_lotes_aptos` | Gauge | Lotes con stock, calidad APTO y sin vencer |

Todas llevan `application="emporio"` por `management.metrics.tags.application`.
El gauge se calcula en cada scrape leyendo `LotRepository` y aplica la misma regla
`InventoryService.available(...)` que usa FEFO; si la base no responde devuelve
`NaN` para no romper el scrape completo.

> **Estado actual**: los tres contadores están registrados en cero, pero todavía
> no se incrementan. La tarea dueña de `InventoryService` debe conectarlos; este
> repositorio evita modificar ese servicio. Los puntos exactos son:
>
> ```java
> // InventoryService.sell(...) — antes de "return sale;" (línea 161)
> metricas.ventaCreada();
>
> // InventoryService.cancelSale(...) — después de "sale.cancellationReason=reason;" (línea 176)
> metricas.anulada();
>
> // InventoryService.receive(...) — después de "audit(l, \"ENTRADA\", ...)" (línea 88)
> metricas.loteRecibido();
> ```
>
> Además hay que inyectar `MetricasInventario` en el constructor de
> `InventoryService` (parámetro nuevo, líneas 30-37). Mientras no se haga, las
> series existen en 0 y el gauge ya es real. No inventes los incrementos en otro
> lugar: se contarían ventas que no se guardaron o se duplicarían reintentos.

Además de estas, actuator publica automáticamente:
`http_server_requests_seconds_*` (método, ruta, status), `jvm_*`,
`hikaricp_connections_*`, `system_cpu_usage`, `process_uptime_seconds`, etc.

## 4. Cómo leer los logs

Formato de consola (una línea por evento):

```
2026-11-28 20:31:02.123 INFO  [abc12345] [admin] emporio.acceso - metodo=GET ruta=/productos status=200 duracion_ms=42 requestId=abc12345 usuario=admin
```

| Campo | Origen |
|---|---|
| `[abc12345]` | MDC `requestId`, inyectado por `CorrelationIdFilter` |
| `[admin]` | MDC `usuario`, inyectado por `UsuarioMdcFilter` cuando hay sesión autenticada |
| `emporio.acceso` | Logger dedicado del access log |
| `metodo`, `ruta`, `status`, `duracion_ms` | `AccessLogFilter`; la ruta nunca incluye query string |
| `requestId`, `usuario` | Se repiten al final para que un colector que solo lea el mensaje también los tenga |

Reglas del access log:

- Una línea por petición, incluidas las que Spring Security rechaza (302 al login,
  401, 403), porque el filtro se ejecuta antes de la cadena de seguridad.
- Nivel `WARN` si status ≥ 500, `INFO` si ≥ 400 y `DEBUG` para 2xx/3xx.
  En producción (`logging.level.cl.emporio=INFO`) los accesos exitosos no se
  muestran; para depurar un caso puntual:
  `logging.level.emporio.acceso=DEBUG`.
- Nunca se registran cuerpos, formularios, query strings ni contraseñas. La
  auditoría de seguridad (login, bloqueo, 403) vive en
  `cl.emporio.security.AuditoriaSeguridad` y usa su propio logger `AUDIT`; el
  formato y los eventos están en [SEGURIDAD.md](SEGURIDAD.md).

`requestId`:

- Se toma de `X-Request-Id` solo si cumple `[A-Za-z0-9_-]{8,64}`; si falta o es
  inválido se genera uno nuevo.
- Se devuelve siempre en la respuesta `X-Request-Id`, incluso en 401/403/500.
- El MDC se limpia en `finally` para que los hilos reutilizados de Tomcat no
  hereden el identificador de otra petición.

Para seguir una petición completa:

```powershell
Select-String -Path .\logs\emporio.log -Pattern 'abc12345'
```

```bash
grep 'abc12345' logs/emporio.log
```

Si el cliente manda `X-Request-Id: abc12345` y el proxy no lo borra, la respuesta
y todas las líneas de esa petición comparten `abc12345`. Un proxy que reescriba
la cabecera con otro valor rompe esa correlación: configuralo para propagarla.

## 5. Scrapear Prometheus

`/actuator/prometheus` es texto plano con autenticación Basic. Ejemplo de
`prometheus.yml`:

```yaml
scrape_configs:
  - job_name: emporio
    metrics_path: /actuator/prometheus
    scheme: https
    basic_auth:
      username: emporio_metrics
      password: ${PROMETHEUS_PASSWORD}
    static_configs:
      - targets: ['emporio.interno:8443']
```

Con HTTP interno (solo red privada) cambiá `scheme: http` y el target. No pongas
las credenciales en texto plano en el YAML versionado: usá `password_file` o
variables del orquestador. Verificá el scrape con:

```bash
curl -s -u "$ADMIN_USER:$ADMIN_PASSWORD" http://127.0.0.1:8080/actuator/prometheus \
  | grep -E '^(emporio_|http_server_requests_seconds_count)'
```

## 6. Dashboards sugeridos (3 paneles)

Con `application="emporio"` como filtro común:

**1. Tasa de ventas (ventas/minuto)**

```promql
sum(rate(emporio_ventas_creadas_total{application="emporio"}[5m])) * 60
```

**2. Errores 5xx (proporción y absolutos)**

```promql
sum(rate(http_server_requests_seconds_count{application="emporio",status=~"5.."}[5m]))
```

```promql
sum(rate(http_server_requests_seconds_count{application="emporio",status=~"5.."}[5m]))
/
sum(rate(http_server_requests_seconds_count{application="emporio"}[5m]))
```

**3. Latencia p95**

El histograma está habilitado por
`management.metrics.distribution.percentiles-histogram.http.server.requests=true`:

```promql
histogram_quantile(0.95,
  sum by (le) (rate(http_server_requests_seconds_bucket{application="emporio"}[5m])))
```

Sugerencias de umbrales: p95 < 500 ms en operaciones normales; investigar si la
tasa de 5xx supera 1 % durante 10 minutos o si el gauge de lotes aptos cae a 0
con ventas activas.

## 7. Healthchecks

### Docker / Docker Compose

El endpoint público no requiere credenciales:

```dockerfile
HEALTHCHECK --interval=30s --timeout=3s --start-period=40s --retries=3 \
  CMD wget -qO- http://127.0.0.1:8080/actuator/health | grep -q '"status":"UP"' || exit 1
```

En Compose:

```yaml
services:
  app:
    healthcheck:
      test: ["CMD-SHELL", "wget -qO- http://127.0.0.1:8080/actuator/health | grep -q '\"status\":\"UP\"'"]
      interval: 30s
      timeout: 3s
      retries: 3
      start_period: 40s
    stop_grace_period: 30s   # mayor que spring.lifecycle.timeout-per-shutdown-phase=20s
```

Si la imagen no trae `wget`, usá `curl -fsS http://127.0.0.1:8080/actuator/health`
o el binario que ya exista en la imagen; no agregues dependencias solo por esto.

### Kubernetes

Los probes públicos evitan guardar credenciales en el manifiesto:

```yaml
livenessProbe:
  httpGet:
    path: /actuator/health/liveness
    port: 8080
  initialDelaySeconds: 30
  periodSeconds: 10
  timeoutSeconds: 3
  failureThreshold: 3
readinessProbe:
  httpGet:
    path: /actuator/health/readiness
    port: 8080
  periodSeconds: 10
  timeoutSeconds: 3
  failureThreshold: 3
startupProbe:
  httpGet:
    path: /actuator/health
    port: 8080
  failureThreshold: 12
  periodSeconds: 5
terminationGracePeriodSeconds: 30
```

`liveness` no debe depender de la base: si MariaDB se cae, el proceso sigue vivo
y K8s no debe reiniciarlo en bucle. `readiness` sí puede reflejar dependencias;
si necesitás ese comportamiento, agregá un grupo de health propio y documentalo
antes de usarlo en el probe.

## 8. Apagado y compresión

- `server.shutdown=graceful` deja de aceptar peticiones nuevas y espera hasta
  20 s (`spring.lifecycle.timeout-per-shutdown-phase`) a que terminen las que
  están en curso. El orquestador debe dar al menos 30 s
  (`stop_grace_period` / `terminationGracePeriodSeconds`).
- `server.compression.enabled=true` usa los tipos MIME por defecto de Spring
  Boot (HTML, CSS, JavaScript, JSON, XML y texto) y el umbral mínimo de 2 KB.
  No se comprimen respuestas pequeñas como `/actuator/health`.

## 9. Diagnóstico rápido

| Síntoma | Causa probable | Qué revisar |
|---|---|---|
| `/actuator/health` responde 404 | Falta `spring-boot-starter-actuator` o la exposición | `management.endpoints.web.exposure.include` y el classpath |
| `/actuator/prometheus` responde 401 | Sin credenciales, credenciales inválidas o usuario sin ADMIN | `curl -u ...`, rol del usuario, `WWW-Authenticate` |
| `/actuator/prometheus` responde 404 | Falta `micrometer-registry-prometheus` | dependencia del pom y `/actuator/metrics` |
| `emporio_ventas_creadas_total` siempre 0 | Contadores aún no conectados a `InventoryService` | sección 3 de este documento |
| No aparecen líneas 2xx en el log | Nivel INFO en producción | `logging.level.emporio.acceso=DEBUG` |
| Cada petición tiene un `requestId` distinto pese a enviar cabecera | Cabecera inválida (formato) o proxy que la reescribe | regex `[A-Za-z0-9_-]{8,64}` y configuración del proxy |
| p95 sin datos en Prometheus | Histograma no aplicado o aún sin tráfico | `http_server_requests_seconds_bucket` y `_count` |

## 10. Qué no está cubierto

- No hay trazas distribuidas (OpenTelemetry): el requestId correlaciona logs,
  no propaga contexto a otros procesos.
- No hay alertas configuradas en el repositorio; los umbrales de la sección 6
  son una recomendación para el sistema de monitoreo.
- Los contadores de ventas quedan en 0 hasta que la tarea de dominio agregue las
  tres llamadas indicadas. El gauge de stock ya funciona porque es de solo
  lectura.

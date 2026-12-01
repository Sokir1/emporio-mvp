# Registro de cambios

Todos los cambios relevantes de Emporio se documentan en este archivo.

El formato sigue [Keep a Changelog](https://keepachangelog.com/es-ES/1.1.0/) y
el proyecto usa versionado semántico. Cada versión publicada corresponde a un tag
`v*` del repositorio.

## [Unreleased]

Cambios posteriores a `3.0.0` (PRs #7–#15, auditoría PR #18 en `main` @ `5992845`, y mejoras PR #19 en `mejoras-2026-11-30`).

### Agregado

- `POST /api/v1/sales` soporta cabecera `Idempotency-Key` con caché acotada, TTL y limpieza de fallos (PR #10, `26ea6c3`).
- Etiquetas imprimibles A5 por lote en `/bodega/lotes/{id}/etiqueta` (PR #12).
- Costo estimado y margen por producto en reportes y exportación CSV (PR #9).
- Selector de ventas filtrado por disponibilidad de ubicación y parámetro opcional `locationId` en `/api/v1/products` (PR #15).

### Corregido

- `GET /api/v1/products?locationId=...&status=...` ahora filtra estado y búsqueda por la ubicación indicada en SQL.
- Formulario de ventas evita filtrar `_csrf` y `saleToken` en la URL al cambiar de ubicación con JS, y pide confirmación antes de descartar líneas (`ed71ca1`).
- `EmporioController.csv()` neutraliza fórmulas incluso en valores multilínea.
- `Escritorio/Emporio.ps1`: corrige la interpolación `"*${sid}:F"` y las banderas `/grant:r` de `icacls`, protege `.tmp` y `CREDENCIALES.txt` antes de escribir contenido sensible, y barre `.sql`/`.tmp` al arrancar (`7b58a24`, `28d32f7`).
- Paginación coherente (`1 de 1`) en listados vacíos (PR #13), búsqueda numérica exacta por número de venta y respuestas 406/415 como ProblemDetail (PR #7, PR #8).
- Baja y reactivación de usuarios con revocación inmediata de sesiones vivas (`d0c606d`).
- Eliminación de N+1 en resumen de ventas y conciliación en una sola consulta agregada (PR #11, PR #14).

### Seguridad

- Bloqueo de login por par `(usuario, IP)` con filtro previo, auditoría `LOGIN_BLOQUEADO`, actualización atómica de intentos y cierre de cuenta solo con ≥3 IPs bloqueadas (`7a2eff8`, `616a5ba`).
- Oculta `unitCost` y exportación CSV de inventario al rol `VENTAS` (PR #7, PR #8).
- Credenciales de escritorio en una sola escritura fuera de la raíz (`d2719f5`) y `docker-compose.yml` en loopback `127.0.0.1` por defecto (`0410327`).

### Cambiado

- SpotBugs en CI/release (PR #7) y actions de workflows pineadas por SHA completo (`a66e305`).
- Cifras verificadas al 2026-12-01: 276 pruebas rápidas (0 fallos), 90,87 % líneas / 88,37 % instrucciones / 68,47 % ramas, SpotBugs 0 bugs.

## [3.0.0] - 2026-11-29

Primera entrega de producción posterior a la 1.0.0: API REST versionada,
reporte ejecutivo, observabilidad, paginación en SQL y una red de pruebas con
umbral de cobertura y análisis estático que rompen el build.

### Agregado

- API REST versionada bajo `/api/v1` con paginación en SQL, errores RFC 7807
  (`application/problem+json`), CSRF por cookie `XSRF-TOKEN` y contrato OpenAPI 3
  en `/v3/api-docs` con Swagger UI en `/swagger-ui.html` (springdoc 2.8.6).
- Reporte ejecutivo en `/reportes/ejecutivo` con ventas e ingreso del período,
  ranking de productos, valorización del inventario por ubicación y vencimientos
  en ventanas de 7/15/30 días; exportación CSV (`/reportes/ejecutivo/csv`) con
  separador `;` y celdas neutralizadas contra inyección de fórmulas.
- Paginación y filtros en SQL para ventas, movimientos, bodega, productos e
  historial de producto (20 registros por página, máximo 100), con controles
  accesibles y los filtros activos conservados en los enlaces
  (`InventoryQueries.Pagina`).
- Stack de observabilidad opcional con perfil `observability`: Prometheus,
  Grafana con dashboard `emporio-inventario` versionado, datasource provisionado
  y logs correlacionados por `requestId` (`docs/OBSERVABILIDAD.md`).
- Actuator y Micrometer con `health` público (solo `status`) e `info`, `metrics`
  y `prometheus` reservados a `ADMIN` por HTTP Basic.
- Migración `V3__constraints_y_indices.sql`: `CHECK` de categoría de producto,
  medio de pago y tipo de movimiento, más los índices FEFO y de historial que
  faltaban (los índices de V2 no se duplican).
- Comandos de servicio inmutables en `cl.emporio.service.command`
  (`SellCommand`, `SaleLineInput`, `ReceiveLotCommand`, `CancelSaleCommand`,
  `TransferCommand`, …) que desacoplan el servicio de los formularios, y
  `BusinessClock` con `Clock` inyectable para las pruebas de vencimiento.
- `SecurityHardeningTest`: suite de regresión OWASP con servidor HTTP real
  (XSS, control de acceso, CSRF, cabeceras, fijación de sesión y bloqueo de
  login).
- `AutorizacionTest` audita por reflexión todos los `@RequestMapping` —incluidos
  reportes y `/api/v1`— y las rutas de documentación y actuator; una ruta nueva
  sin rol declarado hace fallar la prueba.
- Suite de accesibilidad web (`AccessibilityWebTest`) sobre el HTML renderizado y
  los assets estáticos: landmarks, encabezados, etiquetas de formulario, foco,
  contraste declarado y hojas de estilo.
- `MariaDbFullFlowIT` sobre Testcontainers: FEFO multi-lote, bloqueo
  `SELECT ... FOR UPDATE` con 8 hilos, anulación con invariante
  `sum(movements.quantity) == lots.quantity` y Flyway real.
- Pruebas de estrés con concurrencia real (ventas cruzadas, doble anulación y
  recepción/venta/traslado simultáneos) y `docs/CONCURRENCIA-Y-BENCHMARK.md` con
  las mediciones.
- Suite de pruebas de dominio ampliada: FEFO, traslados, anulación de ventas,
  reglas de producto, cantidades y montos, usuarios y concurrencia; más pruebas
  de los comandos de servicio, vencimiento con `BusinessClock` de fecha fija
  (vence hoy = vendible, vence ayer = vencido) y mapeo `Forms` → comandos.
- ADR `0007`–`0010` y `docs/RUNBOOK-INCIDENTES.md`: comandos de servicio y
  ArchUnit, paginación SQL e integridad, API REST v1 con Problem Details,
  observabilidad y conciliación, y el runbook de incidentes (respaldo y
  restauración, bloqueos, conciliación y rotación de credenciales).
- `README.en.md` y `docs/CASE-STUDY.md` en inglés.
- Imagen Docker multi-stage (`Backend/Dockerfile`) con usuario sin privilegios y
  `docker-compose.yml` con MariaDB 11.4, healthchecks, `mem_limit: 512m` y
  volumen persistente.
- Documentación de arquitectura, modelo de datos, compilación, despliegue,
  operación y seguridad.
- Pipeline de CI con matriz Java 21/25 en `main`, cobertura, integración contra
  MariaDB real y validación de la imagen Docker; workflows de CodeQL, releases
  con el jar adjunto y publicación de la imagen en GHCR; Dependabot para
  dependencias Maven y acciones de GitHub.
- Plantillas de issues y de pull request, `CODEOWNERS` y la política de
  seguridad.

### Cambiado

- Versionado del proyecto a **3.0.0** en `Backend/pom.xml`,
  `verification/pom.xml`, la metadata OpenAPI, la imagen `emporio-app:3.0.0` y el
  jar `emporio-3.0.0.jar` que publica el workflow de release.
- El proyecto pasó de Java 17 a Java 21; las dependencias y plugins (springdoc,
  Testcontainers, Surefire) se alinearon con Spring Boot 3.5.6.
- `InventoryService` recibe comandos inmutables de
  `cl.emporio.service.command`; `EmporioController` traduce los `Forms` con
  `FormCommands` y el servicio dejó de importar `cl.emporio.controller`.
  `ApiInventoryController`, `StressConcurrencyTest` y `MariaDbFullFlowIT` se
  adaptaron a `SellCommand`, `SaleLineInput`, `ReceiveLotCommand`,
  `CancelSaleCommand` y `TransferCommand`.
- `Lot.isExpired(LocalDate)` usa la fecha de `BusinessClock` en stock, alertas y
  plantillas; `BusinessClock` admite un `Clock` fijo para pruebas.
- `verification/pom.xml` compila las fuentes del `Backend` e incorpora springdoc
  y `archunit-junit5`; `verify` exige cobertura JaCoCo de **87 % de líneas** y
  **83 % de instrucciones** y `ArchitectureRulesTest` cubre también
  `cl.emporio.api` (servicio, modelo y repositorio no dependen de la API; la API
  no depende de `controller` ni `web`).
- `Backend/pom.xml` ejecuta SpotBugs con `effort=Max`, `threshold=Medium` y
  `failOnError=true`: el análisis queda en cero y cualquier hallazgo nuevo rompe
  el build.
- `V2__indices_y_paginacion.sql` vuelve a ser idéntica a la versión publicada
  para que Flyway no detecte un checksum distinto en bases ya migradas; todo lo
  nuevo se aplica en `V3__constraints_y_indices.sql`.
- Docker de producción: `HEALTHCHECK` sobre `/actuator/health`, dimensionado de
  la JVM fijado en la imagen (`-XX:MaxRAMPercentage=35.0`,
  `-XX:InitialRAMPercentage=10.0`, `-XX:MaxMetaspaceSize=160m`,
  `-XX:ReservedCodeCacheSize=64m`), `mem_limit: 512m` en el servicio `app` y
  `JAVA_OPTS` limitado a opciones que no dependen del tamaño. Compose ya no
  duplica la sonda de salud.
- El job **Integración con MariaDB** de CI corre
  `-Dgroups=mariadb-it -DexcludedGroups=`, de modo que `MariaDbSmokeIT` y
  `MariaDbFullFlowIT` se ejecutan en la misma corrida.
- `ApiDtos` copia defensivamente sus listas (vistas inmutables) antes de
  serializar, y README/arquitectura documentan la API, los reportes y la
  observabilidad.
- El build de CI usa el Maven Wrapper en lugar de un Maven preinstalado.

### Corregido

- El contenedor `app` quedaba al borde del OOM kill: `JAVA_TOOL_OPTIONS` fijaba
  el heap al 70 % de los 512 MB de `mem_limit` y `.env.example` lo subía al 75 %,
  así que la JVM comprometía ~284 MB de heap sobre un conjunto vivo de ~95 MB y
  el RSS medido llegaba a **505 MiB (98 %)**. La imagen ahora fija
  `-XX:MaxRAMPercentage=35.0 -XX:InitialRAMPercentage=10.0
  -XX:MaxMetaspaceSize=160m -XX:ReservedCodeCacheSize=64m` y `JAVA_OPTS` deja de
  repetir los porcentajes (la línea de comandos gana sobre `JAVA_TOOL_OPTIONS`).
  Medido en el smoke: **388 MiB de RSS (76 %)** con tráfico autenticado, y
  **429,9 MiB (84 %)** bajo una carga sostenida de 50 req/s, ambos dentro del
  límite de 512 MB.
- Hallazgos de SpotBugs en `cl.emporio.api` (exposición de listas mutables);
  quedaron resueltos con copias inmutables y se documentaron en
  `Backend/spotbugs-exclude.xml` solo los falsos positivos justificados.
- La suite de accesibilidad y el mapeo de formularios se adaptaron a los
  comandos de servicio, de modo que el refactor de la capa de servicio no dejó
  regresiones de comportamiento en la web.
- El job **Integración con MariaDB** ejecutaba `verify` con solo las pruebas
  etiquetadas, así que el nuevo umbral JaCoCo (pensado para la suite rápida
  completa) lo hacía fallar con 23 % de cobertura. Pasa a la fase `test`: la
  cobertura la miden los jobs de build y cobertura, y la integración valida lo
  que le corresponde, las 5 pruebas sobre MariaDB 11.4 real.

### Seguridad

- `/reportes/**` (inventario y ejecutivo) exige `ADMIN`; `/api/v1/**` exige
  sesión salvo `/api/v1/reconciliation`, que es solo `ADMIN`; la documentación
  OpenAPI/Swagger exige sesión y `actuator` separa `health` público del resto.
- El modelo de amenazas y las recomendaciones de despliegue quedaron
  documentados en `SECURITY.md`, y los procedimientos de respuesta en
  `docs/RUNBOOK-INCIDENTES.md`.

### Verificación de la entrega

- Suite rápida: **232 pruebas**, 0 fallos, JaCoCo **89,41 % de líneas** y
  **86,52 % de instrucciones** (umbral 87 %/83 %), SpotBugs **0 bugs** y
  ArchUnit sin violaciones.
- Integración con MariaDB 11.4 real vía Testcontainers: **5 pruebas**
  (`MariaDbSmokeIT` + `MariaDbFullFlowIT`), 0 fallos.
- CI en `main`: `ci`, `mariadb-it` y CodeQL en verde; release publicada con el
  jar adjunto.

## [1.0.0] - 2026-11-28

Entrega original publicada.

### Agregado

- Registro de ventas con descuento de stock por lote y asignación FEFO.
- Control de existencias por producto, lote, ubicación, calidad y vencimiento.
- Anulación de ventas con reposición al lote original y motivo obligatorio.
- Auditoría de entradas, traslados, ajustes, cambios de calidad, ventas y
  anulaciones mediante movimientos.
- Roles `ADMIN` y `VENTAS`, autenticación por formulario y administración de
  usuarios.
- Interfaz web con Thymeleaf y aplicación de escritorio para Windows con
  WebView2.
- Esquema versionado con Flyway sobre MariaDB y validación de Hibernate.
- Pruebas de dominio básicas en el módulo `verification`.

[Unreleased]: https://github.com/Sokir1/emporio-mvp/compare/v3.0.0...HEAD
[3.0.0]: https://github.com/Sokir1/emporio-mvp/compare/v1.0.0...v3.0.0
[1.0.0]: https://github.com/Sokir1/emporio-mvp/releases/tag/v1.0.0

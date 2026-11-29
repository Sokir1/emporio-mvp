# Registro de cambios

Todos los cambios relevantes de Emporio se documentan en este archivo.

El formato sigue [Keep a Changelog](https://keepachangelog.com/es-ES/1.1.0/) y
el proyecto usa versionado semántico. Cada versión publicada corresponde a un tag
`v*` del repositorio.

## [Unreleased]

### Agregado

- Maven Wrapper (`mvnw` / `mvnw.cmd`) para no depender de un Maven instalado.
- API REST versionada bajo `/api/v1` con paginación en SQL, errores RFC 7807
  (`application/problem+json`), CSRF por cookie `XSRF-TOKEN` y contrato OpenAPI 3
  en `/v3/api-docs` con Swagger UI en `/swagger-ui.html` (springdoc 2.8.6).
- Reporte ejecutivo en `/reportes/ejecutivo` con ventas e ingreso del período,
  ranking de productos, valorización del inventario por ubicación y vencimientos
  en ventanas de 7/15/30 días; exportación CSV (`/reportes/ejecutivo/csv`) con
  separador `;` y celdas neutralizadas contra inyección de fórmulas.
- Stack de observabilidad opcional con perfil `observability`: Prometheus,
  Grafana con dashboard `emporio-inventario` versionado, datasource provisionado
  y logs correlacionados por `requestId` (`docs/OBSERVABILIDAD.md`).
- Pruebas de estrés con concurrencia real (ventas cruzadas, doble anulación y
  recepción/venta/traslado simultáneos) y `docs/CONCURRENCIA-Y-BENCHMARK.md` con
  las mediciones.
- `MariaDbFullFlowIT` sobre Testcontainers: FEFO multi-lote, bloqueo
  `SELECT ... FOR UPDATE` con 8 hilos, anulación con invariante
  `sum(movements.quantity) == lots.quantity` y Flyway real.
- `README.en.md` y `docs/CASE-STUDY.md` en inglés.
- Suite de pruebas de dominio ampliada: FEFO, traslados, anulación de ventas,
  reglas de producto, cantidades y montos, usuarios y concurrencia.
- Pruebas de los comandos de servicio, vencimiento con `BusinessClock` de fecha
  fija (vence hoy = vendible, vence ayer = vencido) y mapeo `Forms` → comandos.
- `AutorizacionTest` audita por reflexión todos los `@RequestMapping` —incluidos
  reportes y `/api/v1`— y las rutas de documentación y actuator; una ruta nueva
  sin rol declarado hace fallar la prueba.
- Actuator y Micrometer con `health` público (solo `status`) y `info`, `metrics`
  y `prometheus` reservados a `ADMIN` por HTTP Basic.
- Imagen Docker multi-stage (`Backend/Dockerfile`) con usuario sin privilegios y
  `docker-compose.yml` con MariaDB 11.4, healthchecks y volumen persistente.
- Documentación de arquitectura, modelo de datos, compilación, despliegue y
  operación.
- Pipeline de CI con matriz Java 21/25 en `main`, cobertura, integración contra
  MariaDB real y validación de la imagen Docker.
- Workflows de CodeQL, releases con el jar adjunto y publicación de la imagen en
  GHCR.
- Dependabot para dependencias Maven y acciones de GitHub.
- Plantillas de issues y de pull request, `CODEOWNERS` y esta política de
  seguridad.

### Cambiado

- El proyecto pasó de Java 17 a Java 21.
- `InventoryService` recibe comandos inmutables de
  `cl.emporio.service.command`; `EmporioController` traduce los `Forms` con
  `FormCommands` y el servicio dejó de importar `cl.emporio.controller`.
  `ApiInventoryController`, `StressConcurrencyTest` y `MariaDbFullFlowIT` se
  adaptaron a `SellCommand`, `SaleLineInput`, `ReceiveLotCommand`,
  `CancelSaleCommand` y `TransferCommand`.
- `Lot.isExpired(LocalDate)` usa la fecha de `BusinessClock` en stock, alertas y
  plantillas; `BusinessClock` admite un `Clock` fijo para pruebas.
- `verification/pom.xml` compila las fuentes del `Backend` e incorpora
  springdoc y `archunit-junit5`; `verify` exige cobertura JaCoCo de **87 % de
  líneas** y **83 % de instrucciones** y `ArchitectureRulesTest` cubre también
  `cl.emporio.api` (servicio, modelo y repositorio no dependen de la API; la API
  no depende de `controller` ni `web`).
- `Backend/pom.xml` ejecuta SpotBugs con `effort=Max`, `threshold=Medium` y
  `failOnError=true`: el análisis queda en cero y cualquier hallazgo nuevo rompe
  el build.
- El job **Integración con MariaDB** de CI corre
  `-Dgroups=mariadb-it -DexcludedGroups=`, de modo que `MariaDbSmokeIT` y
  `MariaDbFullFlowIT` se ejecutan en la misma corrida.
- `ApiDtos` copia defensivamente sus listas (vistas inmutables) antes de
  serializar, y README/arquitectura documentan la API, los reportes y la
  observabilidad.
- La verificación de integridad de fuentes (`scripts/check-source-integrity.py`)
  se retiró del flujo de CI.
- El build de CI usa el Maven Wrapper en lugar de un Maven preinstalado.

### Corregido

- Hallazgos de SpotBugs en `cl.emporio.api` (exposición de listas mutables);
  quedaron resueltos con copias inmutables y se documentaron en
  `Backend/spotbugs-exclude.xml` solo los falsos positivos justificados.
- Conflicto de merge en `docs/ARCHITECTURE.md` resuelto sin perder la deuda
  técnica vigente ni las capacidades de observabilidad.

### Seguridad

- `/reportes/**` (inventario y ejecutivo) exige `ADMIN`; `/api/v1/**` exige
  sesión salvo `/api/v1/reconciliation`, que es solo `ADMIN`; la documentación
  OpenAPI/Swagger exige sesión y `actuator` separa `health` público del resto.
- Se documentó el modelo de amenazas y las recomendaciones de despliegue en
  `SECURITY.md`.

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

[Unreleased]: https://github.com/Sokir1/emporio-mvp/compare/v1.0.0...HEAD
[1.0.0]: https://github.com/Sokir1/emporio-mvp/releases/tag/v1.0.0

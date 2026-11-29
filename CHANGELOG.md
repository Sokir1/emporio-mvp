# Registro de cambios

Todos los cambios relevantes de Emporio se documentan en este archivo.

El formato sigue [Keep a Changelog](https://keepachangelog.com/es-ES/1.1.0/) y
el proyecto usa versionado semántico. Cada versión publicada corresponde a un tag
`v*` del repositorio.

## [Unreleased]

### Agregado

- Maven Wrapper (`mvnw` / `mvnw.cmd`) para no depender de un Maven instalado.
- Cobertura JaCoCo en el módulo `verification`, con reporte HTML y XML en
  `verification/target/site/jacoco/`.
- Dependencias de Testcontainers y Awaitility para futuras pruebas de
  integración etiquetadas `mariadb-it`.
- Suite de pruebas de dominio ampliada: FEFO, traslados, anulación de ventas,
  reglas de producto, cantidades y montos, usuarios y concurrencia.
- Reglas de arquitectura con ArchUnit: `service` no depende de `controller`/`web`,
  `model` no depende de capas externas y `repository` no depende de
  `controller`/`service`.
- Pruebas de mapeo formularios → comandos y de vencimiento con
  `BusinessClock` de fecha fija (vence hoy = vendible, vence ayer = vencido).
- Actuator y Micrometer con endpoints de salud, métricas y Prometheus protegidos
  por rol `ADMIN`.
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
- `Lot.isExpired(LocalDate)` usa la fecha de `BusinessClock` en stock, alertas y
  plantillas; `BusinessClock` admite un `Clock` fijo para pruebas.
- La verificación de integridad de fuentes (`scripts/check-source-integrity.py`)
  se retiró del flujo de CI.
- El build de CI usa el Maven Wrapper en lugar de un Maven preinstalado.

### Seguridad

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

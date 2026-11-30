# 0010 · Observabilidad Prometheus y conciliación de movimientos

- **Estado:** aceptado
- **Fecha:** 2026-11-29
- **Decisores:** equipo de Emporio
- **Ámbito:** operación, métricas y auditoría de integridad

## Contexto y problema

El build ya incluye Actuator y Micrometer, y los endpoints de operación están protegidos, pero la operación real sigue dependiendo de que alguien reporte un problema. No hay tablero, no hay tendencia de ventas, errores o latencia, no hay alertas y los logs no se explotan. Además, la invariante de auditoría `sum(movements.quantity) == lots.quantity` es solo una propiedad de la aplicación: no está en la base y no se verifica de forma periódica. Una escritura manual, una migración de datos o un bug en una ruta nueva pueden dejar un lote descuadrado sin que nadie lo note hasta un cierre de mes.

El problema es definir una observabilidad proporcionada al tamaño del negocio —sin montar una plataforma— que permita responder “¿está funcionando?”, “¿qué está lento?”, “¿cuánto se vende?” y “¿el stock cuadra?”, y que la verificación de la invariante sea repetible y no dependa de la memoria de una persona. También hay que cuidar el costo: el gauge de stock no puede convertirse en una consulta pesada en cada scrape.

## Opciones consideradas

1. **Solo logs.** Cero infraestructura, pero no hay series temporales, tableros ni alertas; investigar es manual y lento.
2. **Actuator + Micrometer/Prometheus + Grafana.** Estándar en Spring Boot, métricas de JVM, HTTP y negocio, dashboards versionados y retención local; requiere un perfil opcional de Compose.
3. **APM/SaaS (Datadog, New Relic).** Potente, pero costo recurrente, dependencia externa y datos de negocio fuera de la LAN; desproporcionado para este negocio.
4. **Verificar la invariante solo a mano con SQL.** Barato, pero se olvida y no deja evidencia; no sirve como control recurrente.
5. **Trigger o `CHECK` en la base para la suma de movimientos.** Un `CHECK` no puede agregar filas de otra tabla; un trigger agrega complejidad, se salta la lógica de la aplicación y complica las migraciones. La invariante es de auditoría, no una restricción de una fila.

## Factores de decisión

- Responder rápido a incidentes con datos, no con intuición.
- Métricas de negocio significativas: ventas, anulaciones, recepciones, stock apto y bloqueos de login.
- Costo operativo bajo y todo versionado en el repositorio.
- Seguridad: métricas detrás de `ADMIN`, sin exponer topología a anónimos.
- La verificación de la invariante debe ser repetible, barata y no corregir nada por sí sola.
- No agregar dependencias ni servicios que el negocio no pueda operar.

## Pros y contras de las opciones

| Opción | Ventajas | Costos |
| --- | --- | --- |
| Solo logs | Nada nuevo que operar | Sin tendencias ni alertas |
| Actuator + Prometheus + Grafana | Estándar, versionado, local y suficiente | Un compose más y dashboards que mantener |
| APM SaaS | Potencia y soporte | Costo, dependencia y datos fuera de la LAN |
| SQL manual | Simple | Se olvida y no deja evidencia |
| Trigger/`CHECK` | Cerca de los datos | No expresa la invariante; acopla la base y la aplicación |

## Decisión

Se usa **Actuator + Micrometer con registro Prometheus**, ya presente en `Backend/pom.xml`, y se agrega un stack **opcional** de Prometheus + Grafana en Docker Compose (perfil `observability`). Se publican solo `health`, `info`, `metrics` y `prometheus`; `health` es público y muestra solo `{"status":"UP"}` —los detalles son para `ADMIN`— y el resto exige rol `ADMIN` por HTTP Basic en una cadena de seguridad propia (`ActuatorSecurityConfig`). Se habilitan `liveness` y `readiness`, el apagado ordenado y el histograma de latencia HTTP; no se exponen `shutdown`, `env`, `heapdump` ni `threaddump`.

Las métricas de negocio viven en `MetricasInventario`: `emporio.ventas.creadas`, `emporio.ventas.anuladas`, `emporio.lotes.recibidos` y el gauge `emporio.stock.lotes_aptos`. Los contadores se incrementan al final de la operación, después de las validaciones y escrituras, de modo que los intentos que fallan antes no cuentan; una falla de commit justo después del incremento es una ventana conocida y se acepta porque el contador es una señal operativa, no contabilidad. El gauge usa `LotRepository.countAptos`, una consulta `count` en SQL con la misma regla FEFO (`InventoryService.available`) que no carga los lotes ni resuelve sus asociaciones, y devuelve `NaN` si la base falla, sin romper el scrape. `AuditoriaSeguridad` publica `emporio.seguridad.bloqueos_login`. Todas las series llevan `application=emporio`; el histograma `http_server_requests_seconds` permite calcular p95 por ruta.

Prometheus scrapea `app:8080/actuator/prometheus` con Basic auth leída de archivos montados (`username_file` y `password_file`), con retención de 15 días y solo loopback por defecto. Grafana provisiona el datasource y el dashboard `emporio-inventario.json` con bloques de JVM, HTTP y negocio; `allowUiUpdates: false` para que el JSON versionado sea la fuente de verdad. Los umbrales de referencia son p95 HTTP mayor a 500 ms, 5xx mayor a 1 %, heap mayor a 90 %, pausas GC p95 mayores a 200 ms, `emporio_stock_lotes_aptos=0` con ventas activas y bloqueos de login mayores a 0.

Para la integridad se adopta una **auditoría de conciliación de solo lectura**: `ApiReconciliationService` calcula en SQL `sum(movements.quantity)` por lote y lo compara con `lots.quantity`; `GET /api/v1/reconciliation` (solo `ADMIN`) devuelve `consistent`, `checkedLots` y las discrepancias (`lotId`, `lotCode`, `productName`, `lotQuantity`, `movementSum`, `difference`). No corrige nada: la decisión es del encargado. La misma comparación se puede ejecutar por SQL en el runbook y aparece en el reporte ejecutivo. No se implementa un `CHECK` ni un trigger: la invariante cruza tablas y la operación de stock ya está diseñada para escribir un `Movement` por cada cambio. La conciliación se corre en la rutina operativa y en la suite de integración con MariaDB; si aparece una diferencia, se investiga y se corrige con un movimiento compensatorio documentado o se restaura un respaldo, nunca borrando movimientos.

## Consecuencias

- **Positivas:** visibilidad de salud, latencia, errores, ventas, stock y seguridad; dashboards y scrape versionados; métricas protegidas; la invariante se puede verificar sin memoria y queda evidencia; el costo es un perfil opcional de Compose; los contadores reflejan operaciones confirmadas salvo la ventana de commit mencionada.
- **Negativas:** el gauge de lotes aptos hace una consulta `count` en cada scrape (no recorre el histórico, pero mantiene una lectura por scrape); los contadores se reinician al reiniciar el proceso (Prometheus lo maneja con `rate` o `increase`, pero un panel de total acumulado debe tenerlo en cuenta); no hay Alertmanager ni trazas distribuidas; Prometheus y Grafana son otro stack que actualizar; la conciliación es O(n) y no repara datos; las credenciales del scrape requieren rotación coordinada.
- **Seguimiento:** cachear el gauge si el volumen lo justifica; agregar Alertmanager y reglas versionadas, y un gauge de discrepancias de conciliación; programar la conciliación diaria con alerta; evaluar OpenTelemetry si aparecen varios servicios; no usar el usuario personal de `ADMIN` para el scrape en producción, sino crear uno dedicado y rotarlo. Migrar el healthcheck del compose de `/login` a `/actuator/health` cuando se confirme que la imagen expone el endpoint.

## Notas de implementación

- `management.endpoints.web.exposure.include=health,info,metrics,prometheus` y `management.endpoint.health.show-details=when-authorized`.
- `ActuatorSecurityConfig` se evalúa con `@Order(0)` y usa `SessionCreationPolicy.STATELESS` con Basic; no toca la sesión de la web.
- `InfoAppContributor` publica la versión desde `build-info` y usa `info.app.*` como fallback.
- El perfil `observability` de `docker-compose.yml` agrega Prometheus 2.55.1 y Grafana 11.3.1; los puertos quedan en loopback (`OBSERVABILITY_BIND`).
- La contraseña del scrape sale de `ADMIN_USERNAME`/`ADMIN_PASSWORD` montados como archivos; si se rota la clave del administrador desde la interfaz, hay que recrear Prometheus para que vuelva a leerla.
- `ApiReconciliationService` usa una consulta agregada (`group by m.lot.id`) y `lots.findAllByOrderByIdDesc`, sin cargar el historial completo en memoria.

## Referencias

- `Backend/src/main/java/cl/emporio/config/ActuatorSecurityConfig.java`.
- `Backend/src/main/java/cl/emporio/config/InfoAppContributor.java`.
- `Backend/src/main/java/cl/emporio/service/metricas/MetricasInventario.java`.
- `Backend/src/main/java/cl/emporio/security/AuditoriaSeguridad.java`.
- `Backend/src/main/java/cl/emporio/service/ReportesService.java` (conciliación del reporte ejecutivo).
- `Backend/src/main/resources/application.properties`.
- `Backend/src/main/java/cl/emporio/api/ApiReconciliationService.java` y `ApiInventoryController.java`.
- `docker-compose.yml` (perfil `observability`) y `docker/observability/`.
- `docs/OBSERVABILIDAD.md`, `docs/OPERACION.md` y `docs/RUNBOOK-INCIDENTES.md`.
- ADR 0002 (bloqueo pesimista) y ADR 0004 (Flyway).

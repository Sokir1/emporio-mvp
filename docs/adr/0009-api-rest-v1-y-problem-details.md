# 0009 · API REST v1 y Problem Details

- **Estado:** aceptado
- **Fecha:** 2026-11-29
- **Decisores:** equipo de Emporio
- **Ámbito:** contrato HTTP para integraciones y documentación

## Contexto y problema

Emporio nació como una aplicación MVC con Thymeleaf (ADR 0001) y no tenía una API pública. Las únicas respuestas JSON eran dos sobres mínimos `{error, message}` para clientes que envían `Accept: application/json` y reciben un 401 o 403. Ahora aparecen necesidades de integración —reportes externos, automatizaciones y una futura aplicación móvil o cliente de escritorio— y no es aceptable hacer scraping del HTML ni depender de endpoints internos sin contrato. A la vez, la web sigue siendo la interfaz principal y no se quiere una SPA ni duplicar las reglas de inventario.

El problema es exponer un contrato JSON versionado, seguro y documentado, que reutilice los servicios y comandos existentes (ADR 0007), conviva con Thymeleaf y tenga errores consistentes. También hay que decidir cómo versionar y cómo documentar sin mantener a mano un YAML que se desactualice.

## Opciones consideradas

1. **No exponer API; consumir HTML o endpoints internos.** Cero código nuevo, pero es frágil, no tiene contrato, los errores no son estables y acopla al cliente a la interfaz.
2. **Reescribir la interfaz como SPA con una API REST única.** Da un contrato limpio, pero duplica el frontend, cambia el modelo de seguridad y rompe la aplicación de escritorio y el renderizado en servidor actual.
3. **API REST versionada `/api/v1` junto a MVC, delegando en los mismos servicios.** Mantiene la web, agrega un contrato explícito y reutiliza las reglas; exige DTOs, seguridad y pruebas de contrato.
4. **GraphQL o RPC.** Flexible para consultas, pero agrega complejidad, herramientas y un modelo de autorización distinto para un dominio pequeño.
5. **Errores ad hoc `{error, message}`.** Simple, pero cada cliente interpreta distinto y no hay un formato común para validación, conflicto o 404.
6. **RFC 7807 `ProblemDetail`.** Formato estándar y extensible, con `type`, `title`, `status`, `detail` e `instance`; Spring lo soporta de forma nativa.
7. **OpenAPI escrito a mano.** Da control, pero se desactualiza; springdoc genera la especificación desde el código y Swagger UI la hace navegable.

## Factores de decisión

- Reutilizar reglas y transacciones; la API no puede escribir stock por su cuenta.
- La web MVC debe seguir funcionando sin cambios.
- Seguridad equivalente: sesión, CSRF en escrituras, roles y auditoría.
- Errores estables y legibles para los clientes, sin trazas ni SQL.
- Documentación viva y versionada; el contrato debe ser visible y probado.
- Versionado explícito para evolucionar sin romper clientes.
- Bajo costo operativo: sin gateway ni servicio adicional.

## Pros y contras de las opciones

| Opción | Ventajas | Costos |
| --- | --- | --- |
| Sin API | Cero mantenimiento | Sin contrato; scraping frágil |
| SPA + REST | Contrato único | Reescribe la interfaz y la seguridad; duplica producto |
| `/api/v1` + MVC | Reutiliza el dominio y mantiene SSR | Dos representaciones y DTOs |
| GraphQL/RPC | Consultas flexibles | Complejidad y autorización nueva |
| `{error, message}` | Trivial | Sin estándar ni validación estructurada |
| ProblemDetail | Estándar y extensible | Migrar handlers y documentar |
| OpenAPI manual | Control | Deriva del código |

## Decisión

Se expone una **API REST versionada en `/api/v1`**, en el paquete `cl.emporio.api`, junto a las pantallas Thymeleaf. Los controladores son una fachada delgada sobre `InventoryQueries` y `InventoryService`: leen catálogo, detalle, alertas, ventas, movimientos y conciliación; registran ventas con `SellCommand`; no duplican FEFO, bloqueo, redondeo ni auditoría. Los DTOs son records de `ApiDtos`, no entidades JPA, para que el contrato no dependa del modelo y para controlar qué se expone.

La autenticación es la **sesión de la aplicación** (`JSESSIONID`); no se agrega JWT ni Basic para la API. Las lecturas y la creación de ventas requieren sesión; `GET /api/v1/reconciliation` exige `ADMIN`. Las escrituras conservan CSRF: `GET /api/v1/csrf` entrega el nombre de la cabecera y el token (también en la cookie `XSRF-TOKEN`), y el cliente lo reenvía en `X-XSRF-TOKEN`. Los 401 y 403 de `/api/v1` se responden en JSON, sin redirigir al login; el 403 mantiene la auditoría `ACCESO_DENEGADO`.

Los errores de la API usan **RFC 7807** (`application/problem+json`): `type` con `urn:emporio:error:<codigo>`, `title`, `status`, `detail`, `instance` y la propiedad estable `error`. Se mapean reglas de negocio a 422, validación de cuerpo o parámetros a 400 con `errors[]`, conflicto de datos a 409, recurso inexistente a 404, método no permitido a 405 y error no controlado a 500 sin detalles internos. `ApiExceptionHandler` se limita a `cl.emporio.api` y corre con precedencia máxima para que `WebAdvice` y `ErrorLoggingAdvice` no devuelvan HTML a un cliente JSON. **Excepción transitoria:** los 401/403 que emiten los handlers de Spring Security antes del MVC conservan el sobre JSON mínimo; se documenta y se deja como seguimiento su migración a `ProblemDetail`, para no cambiar el contrato de seguridad en el mismo release.

La documentación se genera con **springdoc-openapi 2.8.6**: OpenAPI 3 en `/v3/api-docs` y Swagger UI en `/swagger-ui.html`, con `paths-to-match=/api/v1/**` para no documentar las pantallas MVC. Ambas rutas exigen sesión autenticada y tienen una cadena de seguridad propia con una CSP que permite los estilos en línea de Swagger UI; la CSP estricta de las pantallas no se relaja. El contrato se prueba en `ApiV1ContractTest` (forma, errores, CSRF, autorización, conciliación y OpenAPI) y la tabla de autorización de `AutorizacionTest` incluye las rutas nuevas.

El versionado es por prefijo de ruta: los cambios compatibles agregan campos o endpoints en `/api/v1`; un cambio incompatible abre `/api/v2` y mantiene `/v1` durante una ventana de deprecación. No hay negociación por cabecera ni versión en el cuerpo. La web MVC sigue siendo la interfaz canónica; la API no reemplaza las plantillas.

## Consecuencias

- **Positivas:** integraciones con un contrato explícito y versionado; reutilización real de servicios y comandos; errores estándar y documentados; OpenAPI y Swagger generados desde el código; seguridad y auditoría equivalentes a la web; la interfaz MVC no se reescribe.
- **Negativas:** dos representaciones (HTML y JSON) y DTOs que mantener; el mapeo agrega código; la sesión y el CSRF obligan a un cliente a hacer login por formulario y conservar la cookie; springdoc y Swagger UI amplían la superficie y requieren una CSP propia; 401 y 403 aún no usan `ProblemDetail`; la documentación puede derivar si se cambian controladores sin regenerar ni probar.
- **Seguimiento:** unificar 401 y 403 en `ProblemDetail`; agregar las pruebas de contrato al CI y una revisión de cambios incompatibles; evaluar autenticación por token para integraciones servidor a servidor (fuera de alcance); no exponer actuator desde la API; mantener los DTOs separados de las entidades y no agregar lógica de negocio al controlador. Si se agrega `/api/v2`, conservar `/v1` y documentar la deprecación.

## Notas de implementación

- `SecurityConfig` declara `/api/v1/**` autenticado y `/api/v1/reconciliation` solo `ADMIN`; la documentación tiene su propia cadena.
- `ApiAuthenticationEntryPoint` y `ApiAccessDeniedHandler` responden JSON y auditan; no redirigen.
- `ApiExceptionHandler` usa `@RestControllerAdvice(basePackages = "cl.emporio.api")` y `@Order(Ordered.HIGHEST_PRECEDENCE)`.
- `springdoc.paths-to-match=/api/v1/**`; `/v3/api-docs` y `/swagger-ui/**` exigen sesión.
- `ApiV1ContractTest` crea datos con los servicios reales y comprueba la invariante de conciliación.
- La API no expone `POST /productos`, entradas ni anulaciones: esas operaciones siguen siendo de las pantallas MVC por ahora y se agregarán en una versión compatible cuando exista un caso de uso concreto.

## Referencias

- `Backend/src/main/java/cl/emporio/api/` (`ApiInventoryController`, `ApiDtos`, `ApiExceptionHandler`, `OpenApiConfig` y handlers de seguridad).
- `Backend/src/main/java/cl/emporio/config/SecurityConfig.java`.
- `Backend/pom.xml` (`springdoc-openapi-starter-webmvc-ui`).
- `Backend/src/main/resources/application.properties` (`springdoc.*`).
- `verification/src/test/java/cl/emporio/web/ApiV1ContractTest.java`.
- `docs/SEGURIDAD.md` y ADR 0001, 0007.

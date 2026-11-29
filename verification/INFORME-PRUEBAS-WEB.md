# Informe · pruebas web, seguridad y contrato HTTP (Emporio)

Fecha: 2026-11-28 · Worktree: `emp-test-web` · Rama: `Sokir1/emp-test-web`

## 1. Qué se agregó

Paquete `verification/src/test/java/cl/emporio/web/` (no se tocó `pom.xml`, `src/main/java` ni plantillas):

| Archivo | Casos | Contenido |
| --- | --- | --- |
| `WebTestSupport.java` | — | Base de pruebas: contexto completo con perfil `test` (H2), limpieza transaccional en `@BeforeEach` y fábrica de producto/ubicación/lote/venta/usuario. |
| `SecurityTest.java` | 7 | Rutas públicas/privadas, token CSRF en login, POST sin/con CSRF, 403 de `VENTAS` en administración, acceso de `ADMIN`, logout que invalida sesión, cabeceras de seguridad. |
| `LoginFlowTest.java` | 5 | Login correcto → `/`, admin, credenciales incorrectas → `/login?error` con mensaje, cuenta deshabilitada, mensaje de logout. |
| `ControllerContractTest.java` | 13 | `/`, `/productos`, `/ventas`, `/movimientos`, `/bodega`, `/alertas`, detalles, formularios de alta y catálogos reales; ids/clases reales de las plantillas; `/catalogo` documentado como inexistente; errores de validación con 200. |
| `FormsValidationTest.java` | 8 | `Forms.ProductForm`, `Forms.ReceiptForm` (validator directo y HTTP), venta con líneas incompletas/cantidad cero y ajuste negativo; ninguna respuesta 500. |
| `ErrorHandlingTest.java` | 4 | Servidor real (Tomcat, puerto aleatorio): 404 de ruta inexistente, `/productos/9999`, error de negocio de `WebAdvice` (422) y tipo inválido (400), sin trazas ni detalles internos. |
| `BusinessClockTest.java` | 2 | `today()`/`now()` en `America/Santiago`, independiente de la zona por defecto de la JVM. |
| `MariaDbSmokeIT.java` | 1 | `@Tag("mariadb-it")` + Testcontainers `mariadb:11.4` + Flyway + producto/lote + venta mínima y verificación de totales/stock en la base real. |

**Total: 40 tests nuevos** (39 H2 + 1 integración). El build por defecto suma 53 con el `InventoryTest` existente.

## 2. Comandos ejecutados y salida real

### 2.1 Suite rápida (H2, build por defecto)

```text
.\mvnw.cmd -B -ntp -f verification/pom.xml test
...
[INFO] Tests run: 14, Failures: 0, Errors: 0, Skipped: 0 -- in cl.emporio.InventoryTest
[INFO] Tests run:  2, Failures: 0, Errors: 0, Skipped: 0 -- in Reloj de negocio
[INFO] Tests run: 13, Failures: 0, Errors: 0, Skipped: 0 -- in Contrato de las rutas MVC
[INFO] Tests run:  4, Failures: 0, Errors: 0, Skipped: 0 -- in Manejo de errores HTTP
[INFO] Tests run:  8, Failures: 0, Errors: 0, Skipped: 0 -- in Validación de formularios web
[INFO] Tests run:  5, Failures: 0, Errors: 0, Skipped: 0 -- in Flujo de inicio de sesión
[INFO] Tests run:  7, Failures: 0, Errors: 0, Skipped: 0 -- in Seguridad web de Emporio
[INFO] Tests run: 53, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
[INFO] Total time: 56.009 s
```

### 2.2 Comando pedido para MariaDB

```text
.\mvnw.cmd -B -ntp -f verification/pom.xml test -Dgroups=mariadb-it -DexcludedGroups=
[INFO] Tests run: 0, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
[INFO] Total time: 8.818 s
```

Ese comando **no ejecuta `MariaDbSmokeIT`** por tres motivos independientes (detalle en §4): el POM excluye literalmente la etiqueta y `-DexcludedGroups=` no la limpia, el POM no incluye clases `*IT` y Testcontainers 1.21.3 no soporta Docker Engine 29.

### 2.3 Integración MariaDB ejecutada de verdad

Con Testcontainers 1.21.4 (`-Dtestcontainers.version=1.21.4`), `DOCKER_HOST` al pipe real de Docker Desktop (`npipe:////./pipe/docker_engine`) y un lanzador JUnit temporal fuera del repo:

```text
Testcontainers version: 1.21.4
Database: jdbc:mariadb://localhost:60416/emporio_it (MariaDB 11.4)
Successfully applied 1 migration to schema `emporio_it`, now at version v1
[ 1 tests successful ]
[ 0 tests failed ]
```

La prueba verifica `flyway_schema_history`, producto + lote (`10 kg`), venta de `0.250 kg` con total `$250` y stock resultante `9.750`, además de 1 línea de venta y 1 movimiento `VENTA` en MariaDB real.

## 3. Cómo se ejecutó realmente la integración

El build de este worktree partía sin `mvnw.cmd` ni las dependencias de Testcontainers. Se hizo **fast-forward de la rama al commit base del coordinador** `c763f67` (`Sokir1/emporio-base`: wrapper, Java 21, Testcontainers, surefire con `excludedGroups`). No se editó ningún `pom.xml`.

## 4. Inconsistencias y hallazgos (no corregidos, por alcance)

### 4.1 Bloqueantes de la verificación pedida

1. **`-DexcludedGroups=` no anula la exclusión del POM.** `verification/pom.xml:135` fija `<excludedGroups>mariadb-it</excludedGroups>` como valor literal; el `-D` de línea de comandos no reemplaza configuración explícita del plugin. `docs/BUILD.md:50-55` afirma lo contrario. Reproducido: 0 tests.
2. **Surefire no descubre `MariaDbSmokeIT`.** `verification/pom.xml:129-141` no declara `<includes>` y los patrones por defecto son `*Test`, `Test*`, `*Tests`, `*TestCase`; `*IT` no coincide. Haría falta `-Dtest=MariaDbSmokeIT` o un `<includes>` explícito, además de resolver (1).
3. **Testcontainers 1.21.3 no soporta Docker Engine 29.** El BOM de Spring Boot 3.5.6 administra 1.21.3, que fija la API Docker en 1.32; Docker 29 exige ≥1.44 y responde `400 Bad Request`. Se verificó `docker engine 29.9.2, API 1.56`. Con `-Dtestcontainers.version=1.21.4` (API 1.44) la IT pasa. Conviene fijar `testcontainers.version` ≥ 1.21.4 en el POM del coordinador.
4. **Docker Desktop no expone el contexto al test por defecto.** Sin `DOCKER_HOST`, Testcontainers consulta el pipe `docker_cli` (404/400) y falla; con `DOCKER_HOST=npipe:////./pipe/docker_engine` funciona. Es entorno local, no del repo.

### 4.2 Inconsistencias funcionales / de contrato

5. **No existe la ruta `/catalogo`.** `EmporioController.java` no tiene mapping; el test lo documenta como 404. La plantilla `catalog.html` se sirve en `/ubicaciones` (`EmporioController.java:147`), `/proveedores` (`:158`) y `/usuarios` (`:169`). El enunciado la lista como ruta principal.
6. **No existe `Forms.SaleForm`.** `Forms.java:8-44` solo define `ProductForm`, `ReceiptForm`, `LocationForm`, `SupplierForm` y `UserForm`. La venta se recibe como `@RequestParam` sin Bean Validation (`EmporioController.java:128-139`) y valida en el servicio; el test cubre esa vía HTTP.
7. **`/` no es pública.** `SecurityConfig.java:20-23` deja públicas solo `/assets/**`, `/login` y `/error`; cualquier otra ruta exige autenticación. El enunciado dice "`/` y `/login` accesibles sin sesión", pero `/` responde 302 a login. El test lo refleja como redirección.
8. **`/reportes/inventario.csv` no está restringido a ADMIN.** `EmporioController.java:179` y `SecurityConfig.java:22-23`: cualquier usuario autenticado (incluido `VENTAS`) puede exportar el inventario con precios. Si la intención es solo administración, falta el matcher.
9. **`BusinessClock` no permite inyectar un `Clock` fijo.** `BusinessClock.java:6-8` hardcodea `ZoneId.of("America/Santiago")`; no hay bean `Clock`. Además `Lot.isExpired()` usa `LocalDate.now(...)` directamente (`Lot.java:19`), saltándose el reloj de negocio. Se probó contra la hora real de Santiago y contra una zona por defecto distinta.
10. **Los mensajes de Bean Validation dependen del locale de la JVM.** No hay `messages.properties` en `Backend/src/main/resources`; en una JVM en inglés los errores de `Forms` salen en inglés, contra la regla de "todo en español". Los tests no asertan esos textos (solo la estructura y el mensaje propio de `@Pattern`).
11. **Cookie de sesión sin `Secure`.** `application.properties:13-15` configura `http-only` y `same-site=lax`, pero no `secure`; aceptable para uso local HTTP, riesgoso si se publica por HTTPS sin proxy que la fuerce.
12. **Sin límite de intentos de login ni bloqueo temporal.** `SecurityConfig.java:24-25` usa el formulario estándar sin throttling; fuerza bruta posible.
13. **`Bootstrap` solo crea el admin si `users.count()==0`** (`Bootstrap.java:17-22`). Si la base arranca con un usuario `VENTAS` y sin `ADMIN`, no se crea administrador y se puede quedar sin acceso de gestión.
14. **Flyway avisa que MariaDB 11.4 es más nueva que 11.2 (soportada).** Solo warning en la IT; no rompe.

## 5. Lo que no se pudo verificar

- Un **500 genérico** de `WebAdvice` no es forzable sin tocar código: todas las entradas inválidas terminan en 400/422/409. Se verificó que los errores de negocio (422) y los 404/400 no filtran trazas, clases internas ni SQL.
- El **comando de MariaDB tal cual lo pide el enunciado** no ejecuta la IT (ver §4.1); se ejecutó con el lanzador JUnit y Testcontainers 1.21.4 como evidencia alternativa.
- No se ejecutaron pruebas de carga, fuzzing ni análisis DAST.

## 6. Recomendaciones para el coordinador

- En `verification/pom.xml`: `testcontainers.version` ≥ 1.21.4, `<excludedGroups></excludedGroups>` (o propiedad `${excludedGroups}`), e `<includes>` que contemple `MariaDbSmokeIT` (o renombrar la clase a `MariaDbSmokeITest`, que sí coincide con el patrón por defecto).
- Actualizar `docs/BUILD.md:50-55` para reflejar el comportamiento real de `-DexcludedGroups=` y el requisito de Docker Engine ≥ API 1.44.
- Decidir si `/reportes/inventario.csv` debe ser ADMIN y si `/catalogo` debe existir como alias.

# Emporio · Ventas, inventario y bodega

![Java](https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white)
![Versión](https://img.shields.io/badge/versi%C3%B3n-3.0.0-1f6feb)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-3.5.6-6DB33F?logo=springboot&logoColor=white)
![Thymeleaf](https://img.shields.io/badge/Thymeleaf-3.1-005F0F?logo=thymeleaf&logoColor=white)
![MariaDB](https://img.shields.io/badge/MariaDB-11.4-003545?logo=mariadb&logoColor=white)
![Docker](https://img.shields.io/badge/Docker-Compose-2496ED?logo=docker&logoColor=white)
[![CI](https://github.com/Sokir1/emporio-mvp/actions/workflows/ci.yml/badge.svg)](https://github.com/Sokir1/emporio-mvp/actions/workflows/ci.yml)
![Licencia MIT](https://img.shields.io/badge/licencia-MIT-3c873a)

Sistema de ventas e inventario para el **Emporio Frutos Secos y Quesos / Comercializadora Ángel** (Ovalle, Chile). Registra ventas, descuenta existencias por lote con FEFO, controla vencimientos, retenciones y traslados, y deja trazabilidad de cada cambio de stock. La interfaz web está hecha con Thymeleaf; una aplicación Windows con WebView2 muestra esa misma web y administra el arranque local.

Además de las pantallas, la aplicación expone una **API REST versionada** (`/api/v1`) documentada con OpenAPI/Swagger, un **reporte ejecutivo** con exportación CSV (`/reportes/ejecutivo`) y un **stack opcional de observabilidad** (Prometheus + Grafana con dashboard versionado). El build corre SpotBugs, reglas de arquitectura con ArchUnit y un umbral de cobertura JaCoCo: la calidad no depende de revisar el log.

## Capturas

| Catálogo | Venta |
| --- | --- |
| ![Catálogo](docs/screenshots/catalogo.png) | ![Venta](docs/screenshots/venta.png) |

| Bodega | Acceso |
| --- | --- |
| ![Bodega](docs/screenshots/bodega.png) | ![Acceso](docs/screenshots/login.png) |

| Móvil | Comprobante impreso |
| --- | --- |
| ![Catálogo en móvil](docs/screenshots/movil-catalogo.png) | ![Comprobante](docs/screenshots/venta-impresion.png) |

## El dominio en 6 reglas

1. **FEFO.** Al vender, los lotes aptos de la ubicación elegida se ordenan por vencimiento ascendente —los lotes sin vencimiento van al final—, luego por fecha de recepción e id. Se consume primero el que vence antes (`InventoryService.sell`).
2. **Stock vendible por lote.** Un lote es vendible solo si tiene cantidad mayor que cero, calidad `APTO`, no está vencido y pertenece a la ubicación seleccionada. Un lote que vence hoy todavía se puede vender; los retenidos y vencidos se informan aparte (`InventoryService.available`).
3. **Bloqueo por producto.** Toda escritura de stock bloquea el producto con `SELECT ... FOR UPDATE`. En una venta con varios productos, los bloqueos se toman siempre en orden ascendente de id; dos ventas no pueden descontar las mismas existencias (`ProductRepository.lockById`).
4. **Anulación con reposición.** Anular una venta exige motivo, repone cada tramo al lote original y deja la venta marcada como anulada. No se puede anular dos veces ni anular una parte de la venta (`InventoryService.cancelSale`).
5. **Auditoría de movimientos.** Cada entrada, traslado, ajuste, cambio de calidad, venta y anulación genera un `Movement` con lote, tipo, delta, actor, motivo, fecha y venta asociada. Se escribe en la misma transacción que el cambio de stock.
6. **Unidades y redondeo.** `kg` admite hasta 3 decimales; `unidad` exige cantidades enteras. Los precios y totales son montos enteros en pesos chilenos. Las cantidades se guardan como `DECIMAL(12,3)` y una venta repartida entre lotes redondea una sola vez por producto, no por tramo.

La explicación completa está en [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) y el diccionario de tablas en [docs/MODELO-DE-DATOS.md](docs/MODELO-DE-DATOS.md).

## Arquitectura

```mermaid
flowchart LR
    subgraph Clientes
        Browser[Navegador]
        Desktop[Emporio.exe<br/>WinForms + WebView2]
    end

    subgraph App["Aplicación Spring Boot"]
        Security[Spring Security<br/>form login y roles]
        MVC[EmporioController<br/>Spring MVC]
        Api[ApiInventoryController<br/>API REST /api/v1]
        Reports[ReportesController<br/>reporte ejecutivo]
        Views[18 plantillas + layout]
        Service[InventoryService<br/>escritura transaccional]
        Queries[InventoryQueries<br/>lecturas]
        Repos[Spring Data JPA]
        Flyway[Flyway]
        Actuator[Actuator + Micrometer<br/>/actuator]
    end

    DB[(MariaDB 11.x)]

    Browser -->|HTTP| Security
    Desktop -->|HTTP 127.0.0.1| Security
    Security --> MVC
    Security --> Api
    Security --> Reports
    Security --> Actuator
    MVC --> Views
    MVC --> Service
    MVC --> Queries
    Api --> Service
    Api --> Queries
    Reports --> Service
    MVC -.->|lecturas directas| Repos
    Service --> Repos
    Queries --> Repos
    Repos --> DB
    Flyway -->|crea y versiona el esquema| DB
    Prometheus[Prometheus/Grafana<br/>perfil observability] -.->|scrape ADMIN| Actuator
```

Thymeleaf renderiza en el servidor: los formularios son `POST` con CSRF y la respuesta es una redirección. La **API REST** (`/api/v1`) es una fachada JSON sobre los mismos servicios, con CSRF por cookie, errores RFC 7807 y contrato OpenAPI en `/v3/api-docs`; Swagger UI queda en `/swagger-ui.html` y exige sesión. La aplicación de escritorio no reimplementa la interfaz: abre la misma web en WebView2 contra el backend local. Flyway crea el esquema y Hibernate lo valida (`ddl-auto=validate`).

## API REST y reportes

La API versionada comparte las reglas de negocio con las pantallas: no escribe stock por su cuenta ni duplica validaciones. Responde JSON, traduce los errores a `application/problem+json` (RFC 7807) y documenta el contrato con OpenAPI 3.

| Endpoint | Qué hace |
| --- | --- |
| `GET /api/v1/products`, `GET /api/v1/products/{id}` | Catálogo paginado y detalle con lotes y disponibilidad |
| `GET /api/v1/alerts` | Stock bajo y vencimientos próximos (14 días) |
| `GET /api/v1/sales`, `POST /api/v1/sales` | Ventas recientes y registro de venta con FEFO |
| `GET /api/v1/movements` | Auditoría de movimientos paginada |
| `GET /api/v1/reconciliation` | Conciliación `sum(movements) == lot.quantity` (solo `ADMIN`) |
| `GET /api/v1/csrf` | Token CSRF para las escrituras |

Las lecturas y la venta exigen sesión; la conciliación es solo `ADMIN`. Para escribir, envía el token de `/api/v1/csrf` en la cabecera `X-XSRF-TOKEN` (o la cookie `XSRF-TOKEN`). Ejemplo con `curl` reutilizando la sesión del formulario de login:

```powershell
curl -c cookies.txt http://127.0.0.1:8080/login -o login.html
# copia el value del input _csrf de login.html
curl -b cookies.txt -c cookies.txt -d "_csrf=<token>&username=admin&password=<clave>" http://127.0.0.1:8080/login
curl -b cookies.txt "http://127.0.0.1:8080/api/v1/products?page=1&size=20"
```

`GET /reportes/ejecutivo` (solo `ADMIN`) muestra el reporte del período —por defecto los últimos 30 días—: ventas válidas e ingreso, ranking de productos, valorización del inventario por ubicación (vendible y físico) y lotes por vencer en ventanas de 7, 15 y 30 días. `GET /reportes/ejecutivo/csv` lo descarga con separador `;`; las celdas que empiezan con `=`, `+`, `-` o `@` se neutralizan para que la planilla no las ejecute como fórmula.

## Cómo correrlo

### Docker Compose (3 comandos)

```powershell
git clone https://github.com/Sokir1/emporio-mvp.git
cd emporio-mvp
docker compose up -d --build
```

Cuando `docker compose ps` muestre el servicio `app` como `healthy`, abre <http://127.0.0.1:8080>. Sin `.env`, el stack usa las credenciales de desarrollo conocidas de `docker-compose.yml`; para claves propias, copia `.env.example` a `.env` antes de levantar. El administrador inicial se crea al arrancar con `ADMIN_PASSWORD`; los detalles de variables, respaldos y producción están en [docs/DESPLIEGUE.md](docs/DESPLIEGUE.md).

La web se publica **solo en loopback** (`APP_BIND=127.0.0.1`): un clon recién bajado no queda expuesto en la red local. Para probarla desde otro equipo a propósito, define `APP_BIND=0.0.0.0` en `.env` y reinicia el contenedor; no lo hagas en un equipo compartido sin TLS ni cortafuegos, porque la web queda accesible para toda la LAN. La base de datos nunca publica su puerto.

Con el perfil de observabilidad (`docker compose --profile observability up -d`) se suman Prometheus en <http://127.0.0.1:9090> y Grafana en <http://127.0.0.1:3000>, con el dashboard `emporio-inventario` ya provisionado. La guía está en [docs/OBSERVABILIDAD.md](docs/OBSERVABILIDAD.md).

**Presupuesto de memoria:** el servicio `app` corre con `mem_limit: 512m` y la imagen fija el dimensionado de la JVM para no rozar el límite: `-XX:MaxRAMPercentage=35.0 -XX:InitialRAMPercentage=10.0 -XX:MaxMetaspaceSize=160m -XX:ReservedCodeCacheSize=64m`. Con tráfico autenticado el RSS medido fue **388 MiB** en el smoke y **429,9 MiB** bajo una carga sostenida de **50 req/s**, ambos dentro de los 512 MB. No repitas `-XX:MaxRAMPercentage` en `JAVA_OPTS`: la línea de comandos gana sobre `JAVA_TOOL_OPTIONS` y el límite del contenedor dejaría de respetarse. El detalle está en [docs/DESPLIEGUE.md](docs/DESPLIEGUE.md).

**Qué está verificado:** la compilación del backend, SpotBugs en cero y la suite de `verification` con H2 se ejecutaron en este repositorio con el Maven Wrapper (ver [Verificación](#verificación)). La ruta Docker requiere Docker Desktop y se comprueba con los comandos de `docs/DESPLIEGUE.md`; la suite rápida no levanta contenedores, mientras que las pruebas etiquetadas `mariadb-it` usan Testcontainers y se ejecutan aparte.

### Vía manual con Maven

Requisitos: JDK 21 o superior, una instancia de MariaDB 11.x y el Maven Wrapper incluido en el repositorio (no hace falta instalar Maven). Crea una base `emporio` con codificación `utf8mb4` y un usuario con permisos para aplicar las migraciones y operar sobre ella.

```powershell
.\mvnw.cmd -B -f Backend/pom.xml clean package

$env:DB_URL = 'jdbc:mariadb://127.0.0.1:3306/emporio'
$env:DB_USER = 'emporio_app'
$env:DB_PASSWORD = 'tu_clave_local'
$env:ADMIN_PASSWORD = 'elige_una_clave_inicial_de_12_o_mas_caracteres'

java -jar Backend/target/emporio-3.0.0.jar
```

En Linux o macOS usa `./mvnw` y `export` en lugar de `$env:`. Abre <http://127.0.0.1:8080>; el usuario inicial es `admin` y la contraseña es la que definiste en `ADMIN_PASSWORD`. Esa clave se usa solo al crear la primera cuenta: si la base ya tiene usuarios, no reemplaza una contraseña existente. La contraseña debe tener entre 12 caracteres y 72 bytes.

Flyway crea el esquema, Hibernate lo valida y la aplicación escucha en `127.0.0.1:8080` por defecto. Las credenciales se configuran por variables de entorno y no se guardan en Git.

## Verificación

```powershell
$env:MAVEN_OPTS = '-Xmx512m'
.\mvnw.cmd -B -f Backend/pom.xml clean verify
.\mvnw.cmd -B -f verification/pom.xml clean verify
```

`Backend/pom.xml verify` compila, empaqueta y ejecuta **SpotBugs** con `effort=Max` y `failOnError=true`: el análisis debe quedar en cero y cualquier hallazgo nuevo rompe el build (`Backend/spotbugs-exclude.xml` solo documenta falsos positivos justificados). `verification/pom.xml verify` compila las fuentes reales de `Backend/src/main/java`, carga las vistas de `Frontend` y ejecuta la suite con H2 en memoria; no necesita MariaDB ni Docker. El **umbral JaCoCo** (87 % de líneas y 83 % de instrucciones) falla el build ante una regresión, y `ArchitectureRulesTest` (ArchUnit) impide que `service`, `model` o `repository` dependan de `controller`, `web` o `api`. Al terminar queda el reporte en `verification/target/site/jacoco/index.html`.

**Resultado verificado (2026-12-01, rama `mejoras-2026-11-30`)**: la suite rápida reporta **276 pruebas, 0 fallos, 0 errores** en **34 suites**, sobre **105 clases analizadas**, con **90,87 % de cobertura de líneas** (1.682 de 1.851), **88,37 % de instrucciones** (11.229 de 12.707) y **68,47 % de ramas** (710 de 1.037); el umbral de 87 %/83 % se cumple. `Backend` termina con **SpotBugs en 0 bugs** y `BUILD SUCCESS`. La suite `mariadb-it` (5 pruebas: `MariaDbSmokeIT` + `MariaDbFullFlowIT`) no se ejecutó en esta corrida porque requiere Docker.

Para ejecutar las mismas pruebas contra MariaDB, apunta las variables a una base de pruebas **vacía y exclusiva** (las pruebas vacían tablas de inventario):

```powershell
$env:TEST_DB_URL = 'jdbc:mariadb://127.0.0.1:3307/emporio_test'
$env:TEST_DB_USER = 'emporio_test'
$env:TEST_DB_PASSWORD = 'tu_clave_de_pruebas'

.\mvnw.cmd -f verification/pom.xml test -Dtest.profile=maria-test
```

Las pruebas de integración etiquetadas `mariadb-it` corren aparte con Testcontainers: incluyen `MariaDbSmokeIT` y `MariaDbFullFlowIT` (FEFO, concurrencia con `FOR UPDATE`, anulación y Flyway real). Se ejecutan con `-Dgroups=mariadb-it -DexcludedGroups=`; los comandos y la diferencia entre prueba rápida e integración están en [docs/BUILD.md](docs/BUILD.md). GitHub Actions compila y ejecuta todo en entornos aislados, con un job dedicado a MariaDB.

## Estructura

| Ruta | Contenido |
| --- | --- |
| `Backend/` | Proyecto Spring Boot: configuración, controladores MVC, API REST, servicios, entidades, repositorios y migraciones Flyway |
| `Backend/src/main/java/cl/emporio/api/` | API versionada `/api/v1`: controlador, DTOs, errores RFC 7807, conciliación y configuración OpenAPI |
| `Backend/src/main/resources/db/migration/` | Migraciones versionadas del esquema (`V1__inventario.sql`, `V2__indices_y_paginacion.sql` y `V3__constraints_y_indices.sql`) |
| `Frontend/` | 18 plantillas Thymeleaf + `layout.html` (19 archivos), CSS, JavaScript y la marca SVG |
| `Escritorio/` | Código C# de Windows Forms + WebView2, abridores y scripts de arranque, respaldo y parada |
| `verification/` | Módulo Maven independiente que compila las fuentes de `Backend` y ejecuta las pruebas del sistema sobre H2 o MariaDB |
| `docs/` | Arquitectura, ADRs, modelo de datos, compilación, despliegue, observabilidad, concurrencia y runbook de incidentes |
| `docs/adr/` | Diez decisiones de arquitectura en formato MADR (`0001`–`0010`) |
| `docs/RUNBOOK-INCIDENTES.md` | Respuesta a incidentes: restauración, bloqueos, conciliación y credenciales |
| `.github/workflows/ci.yml` | Compilación, verificación, cobertura, integración con MariaDB y validación de Docker |
| `docker-compose.yml` y `Backend/Dockerfile` | Arranque de la aplicación y MariaDB con Docker Compose |
| `docker/observability/` | Prometheus, datasource de Grafana y dashboard versionado (perfil `observability`) |

## Alcance y limitaciones

- Las ventas son **registros internos**: no emiten boletas ni facturas del SII. El sistema no es un punto de venta fiscal.
- No integra balanzas, códigos de barras, órdenes de compra ni devoluciones parciales. La anulación devuelve la venta completa a sus lotes originales.
- Ventas, movimientos, bodega, productos e historial de producto están paginados en SQL (20 registros por página, máximo 100) y aceptan filtros por texto, fecha, estado, tipo, calidad o ubicación según la pantalla; la API `/api/v1` usa `page`/`size` sobre las mismas consultas. La exportación CSV y las métricas del tablero siguen resolviéndose sobre el catálogo completo.
- La API REST cubre consulta, venta y conciliación; la administración de catálogo, bodega y usuarios se hace por la web.
- Una instalación atiende un negocio; las ubicaciones son lugares de bodega, no sucursales. Los roles disponibles son `ADMIN` y `VENTAS`.
- La observabilidad es opcional: el perfil `observability` levanta Prometheus y Grafana; sin él no hay tablero y el health público solo informa `status`. Las alertas son de pantalla (reposición y vencimiento), sin notificaciones externas.
- La aplicación de escritorio es Windows: depende del paquete local, de Java y de WebView2 Runtime. La web puede ejecutarse en otro sistema operativo.
- El build exige SpotBugs limpio y el umbral JaCoCo; las pruebas de integración con MariaDB usan Testcontainers y corren en CI, no en el build rápido.

La validación con las personas del negocio, su catálogo y sus reglas operativas sigue siendo necesaria antes de usar el sistema como registro único.

## Documentación

- [Arquitectura](docs/ARCHITECTURE.md): contexto, contenedores, modelo de datos, flujos y concurrencia.
- [Modelo de datos](docs/MODELO-DE-DATOS.md): diccionario de todas las tablas y columnas.
- [Decisiones de arquitectura](docs/adr/): diez ADR en formato MADR (`0001`–`0010`).
- [Runbook de incidentes](docs/RUNBOOK-INCIDENTES.md): severidades, restauración verificada, esperas por `SELECT ... FOR UPDATE`, conciliación de stock y rotación de credenciales.
- [Compilación y pruebas](docs/BUILD.md): build, pruebas rápidas, MariaDB/Testcontainers y JaCoCo.
- [Observabilidad](docs/OBSERVABILIDAD.md): Prometheus, Grafana, métricas JVM/HTTP/negocio y logs correlacionados.
- [Concurrencia y benchmark](docs/CONCURRENCIA-Y-BENCHMARK.md): pruebas de estrés, invariantes y mediciones.
- [Estudio de caso](docs/CASE-STUDY.md): recorrido del proyecto, decisiones y resultados.
- [Seguridad](docs/SEGURIDAD.md): modelo de amenazas, controles, CSRF, límite de intentos y rotación de credenciales.
- [Despliegue con Docker](docs/DESPLIEGUE.md): variables, puertos, respaldos y producción.
- [Aplicación de escritorio](docs/ESCRITORIO.md): compilación del paquete Windows y estructura del ZIP.
- [Contribución](CONTRIBUTING.md): puesta en marcha, reglas de cambio y checklist de PR.
- [Read me en inglés](README.en.md): the same overview in English.

## Licencia y procedencia

Código distribuido bajo licencia **MIT** ([LICENSE](LICENSE)). Las bibliotecas de
WebView2 conservan sus [licencias](Escritorio/dependencias/webview2/LICENSE.txt) y
avisos originales, y el logo/marca del negocio no se cede con la licencia del
código. La entrega original publicada sin modificaciones queda en el tag
[v1.0.0](https://github.com/Sokir1/emporio-mvp/releases/tag/v1.0.0).

Repositorio de portafolio: [Sokir1](https://github.com/Sokir1).

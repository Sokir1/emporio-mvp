# Emporio · Sales, inventory and warehouse

![Java](https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-3.5.6-6DB33F?logo=springboot&logoColor=white)
![Thymeleaf](https://img.shields.io/badge/Thymeleaf-3.1-005F0F?logo=thymeleaf&logoColor=white)
![MariaDB](https://img.shields.io/badge/MariaDB-11.4-003545?logo=mariadb&logoColor=white)
![Docker](https://img.shields.io/badge/Docker-Compose-2496ED?logo=docker&logoColor=white)
[![CI](https://github.com/Sokir1/emporio-mvp/actions/workflows/ci.yml/badge.svg)](https://github.com/Sokir1/emporio-mvp/actions/workflows/ci.yml)
![License MIT](https://img.shields.io/badge/license-MIT-3c873a)

A sales, inventory and warehouse system for **Emporio Frutos Secos y Quesos / Comercializadora Ángel**, a food retailer in Ovalle, Chile. It records sales, decrements stock lot by lot under FEFO (first-expired, first-out), tracks expiry dates, quality holds and warehouse transfers, and keeps a durable audit trail for every stock change. The web UI is server-rendered with Thymeleaf. A Windows desktop shell (WinForms + WebView2) wraps that same web app and manages its local backend.

Beyond the screens, the application exposes a **versioned REST API** (`/api/v1`) documented with OpenAPI/Swagger, an **executive report** with CSV export (`/reportes/ejecutivo`), and an **optional observability stack** (Prometheus + Grafana with a provisioned dashboard). The build runs SpotBugs, ArchUnit architecture rules and a JaCoCo coverage threshold, so quality does not depend on reading logs.

## Screenshots

| Catalog | New sale |
| --- | --- |
| ![Catalog](docs/screenshots/catalogo.png) | ![New sale](docs/screenshots/venta.png) |

| Warehouse | Sign in |
| --- | --- |
| ![Warehouse](docs/screenshots/bodega.png) | ![Sign in](docs/screenshots/login.png) |

| Mobile catalog | Printed receipt |
| --- | --- |
| ![Catalog on mobile](docs/screenshots/movil-catalogo.png) | ![Printed receipt](docs/screenshots/venta-impresion.png) |

## The domain in six rules

1. **FEFO allocation.** When selling, eligible lots in the chosen location are ordered by earliest expiry first — lots with no expiry go last — then by received date and id. The lot that expires soonest is consumed first (`InventoryService.sell`).
2. **Sellable stock is defined per lot.** A lot is sellable only when its quantity is greater than zero, its quality is `APTO`, it has not expired, and it belongs to the selected location. A lot expiring today is still sellable; held and expired lots are reported separately (`InventoryService.available`).
3. **The lock scope is the product.** Every stock write locks the product row with `SELECT ... FOR UPDATE`. A sale spanning several products always acquires those locks in ascending product-id order, so two sales cannot decrement the same stock concurrently (`ProductRepository.lockById`).
4. **Cancellation restores stock.** Cancelling a sale requires a reason, returns every line to its original lot, and marks the sale as cancelled. A sale cannot be cancelled twice, and it cannot be cancelled partially (`InventoryService.cancelSale`).
5. **Every movement is audited.** Each receipt, transfer, adjustment, quality change, sale and cancellation writes a `Movement` row with lot, type, delta, actor, reason, timestamp and the related sale. It is written in the same transaction as the stock change.
6. **Units and rounding.** `kg` accepts up to three decimals; `unidad` requires whole quantities. Prices and totals are integer amounts in Chilean pesos. Quantities are stored as `DECIMAL(12,3)`, and a sale split across lots is rounded once per product, not once per line.

The full design is in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md); the table and column dictionary is in [docs/MODELO-DE-DATOS.md](docs/MODELO-DE-DATOS.md).

## Architecture

```mermaid
flowchart LR
    subgraph Clients
        Browser[Web browser]
        Desktop[Emporio.exe / EmporioApp.exe<br/>WinForms + WebView2]
    end

    subgraph App["Spring Boot application"]
        Security[Spring Security<br/>form login and roles]
        MVC[EmporioController<br/>Spring MVC]
        Api[ApiInventoryController<br/>REST API /api/v1]
        Reports[ReportesController<br/>executive report]
        Views[18 Thymeleaf templates]
        Service[InventoryService<br/>transactional writes]
        Queries[InventoryQueries<br/>read models]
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
    MVC -.->|direct reads| Repos
    Service --> Repos
    Queries --> Repos
    Repos --> DB
    Flyway -->|creates and versions the schema| DB
    Prometheus[Prometheus/Grafana<br/>observability profile] -.->|ADMIN scrape| Actuator
```

Thymeleaf renders on the server: forms are `POST` requests protected by CSRF and successful writes answer with a redirect. The **REST API** (`/api/v1`) is a JSON façade over the same services, with cookie CSRF, RFC 7807 errors and an OpenAPI contract at `/v3/api-docs`; Swagger UI lives at `/swagger-ui.html` and requires a session. The desktop app does not reimplement the UI — it opens the same web app in WebView2 against the local backend. Flyway owns the schema; Hibernate validates it (`ddl-auto=validate`).

## REST API and reports

The versioned API shares business rules with the screens: it never writes stock on its own or duplicates validation. It answers JSON, translates errors to `application/problem+json` (RFC 7807) and documents the contract with OpenAPI 3.

| Endpoint | Purpose |
| --- | --- |
| `GET /api/v1/products`, `GET /api/v1/products/{id}` | Paginated catalog and product detail with lots and availability |
| `GET /api/v1/alerts` | Low stock and expiries within 14 days |
| `GET /api/v1/sales`, `POST /api/v1/sales` | Recent sales and FEFO-checked sale registration |
| `GET /api/v1/movements` | Paginated stock audit trail |
| `GET /api/v1/reconciliation` | `sum(movements) == lot.quantity` reconciliation (`ADMIN` only) |
| `GET /api/v1/csrf` | CSRF token for writes |

Reads and sales require a session; reconciliation is `ADMIN` only. To write, send the token from `/api/v1/csrf` in the `X-XSRF-TOKEN` header (or the `XSRF-TOKEN` cookie). A `curl` example reusing the login-form session:

```powershell
curl -c cookies.txt http://127.0.0.1:8080/login -o login.html
# copy the value of the _csrf input from login.html
curl -b cookies.txt -c cookies.txt -d "_csrf=<token>&username=admin&password=<password>" http://127.0.0.1:8080/login
curl -b cookies.txt "http://127.0.0.1:8080/api/v1/products?page=1&size=20"
```

`GET /reportes/ejecutivo` (`ADMIN` only) shows the period report — the last 30 days by default: valid sales and revenue, product ranking, inventory valuation per location (sellable and physical), and lots expiring in 7-, 15- and 30-day windows. `GET /reportes/ejecutivo/csv` downloads it with `;` separators; cells starting with `=`, `+`, `-` or `@` are neutralised so spreadsheets do not execute them as formulas.

## Running it

### Docker Compose (three commands)

```powershell
git clone https://github.com/Sokir1/emporio-mvp.git
cd emporio-mvp
docker compose up -d --build
```

Once `docker compose ps` reports the `app` service as `healthy`, open <http://127.0.0.1:8080>. Without a `.env` file the stack uses the known development credentials from `docker-compose.yml`; for your own keys, copy `.env.example` to `.env` before starting. The initial administrator is created at startup from `ADMIN_PASSWORD`. Variables, backups and production notes are covered in [docs/DESPLIEGUE.md](docs/DESPLIEGUE.md).

With the observability profile (`docker compose --profile observability up -d`) Prometheus is added at <http://127.0.0.1:9090> and Grafana at <http://127.0.0.1:3000>, with the `emporio-inventario` dashboard already provisioned. See [docs/OBSERVABILIDAD.md](docs/OBSERVABILIDAD.md).

**What has actually been verified:** the backend build and the `verification` suite on H2 were run in this repository with the Maven Wrapper (see [Verification](#verification)). The Docker path needs Docker Desktop and is exercised with the commands in `docs/DESPLIEGUE.md`; the fast suite starts no containers, while tests tagged `mariadb-it` use Testcontainers and run separately.

### Manual Maven run

Requirements: JDK 21 or newer, a MariaDB 11.x instance, and the Maven Wrapper committed to the repository (Maven itself does not need to be installed). Create an `emporio` database with `utf8mb4` encoding and a user allowed to apply migrations and operate on it.

```powershell
.\mvnw.cmd -B -f Backend/pom.xml clean package

$env:DB_URL = 'jdbc:mariadb://127.0.0.1:3306/emporio'
$env:DB_USER = 'emporio_app'
$env:DB_PASSWORD = 'your_local_password'
$env:ADMIN_PASSWORD = 'pick_an_initial_password_of_12_or_more_characters'

java -jar Backend/target/emporio-1.0.0.jar
```

On Linux or macOS use `./mvnw` and `export` instead of `$env:`. Open <http://127.0.0.1:8080>; the initial username is `admin` and the password is the one you set in `ADMIN_PASSWORD`. That password is only used when creating the first account: if the database already has users, it does not replace an existing password. The initial administrator password must be between 12 characters and 72 bytes.

Flyway creates the schema, Hibernate validates it, and the application listens on `127.0.0.1:8080` by default. Credentials come from environment variables and are never committed to Git.

## Verification

```powershell
$env:MAVEN_OPTS = '-Xmx512m'
.\mvnw.cmd -B -f Backend/pom.xml clean verify
.\mvnw.cmd -B -f verification/pom.xml clean verify
```

`Backend/pom.xml verify` compiles, packages and runs **SpotBugs** with `effort=Max` and `failOnError=true`: the analysis must stay at zero and any new finding fails the build (`Backend/spotbugs-exclude.xml` only documents justified false positives). `verification/pom.xml verify` compiles the real sources from `Backend/src/main/java`, loads the views from `Frontend`, and runs the suite against in-memory H2; it needs neither MariaDB nor Docker. The **JaCoCo threshold** (87% lines and 83% instructions) fails the build on coverage regressions, and `ArchitectureRulesTest` (ArchUnit) prevents `service`, `model` and `repository` from depending on `controller`, `web` or `api`. The HTML report is left at `verification/target/site/jacoco/index.html`.

To run the same tests against MariaDB, point the variables at an **empty, dedicated** test database (the tests truncate inventory tables):

```powershell
$env:TEST_DB_URL = 'jdbc:mariadb://127.0.0.1:3307/emporio_test'
$env:TEST_DB_USER = 'emporio_test'
$env:TEST_DB_PASSWORD = 'your_test_password'

.\mvnw.cmd -f verification/pom.xml test -Dtest.profile=maria-test
```

Integration tests tagged `mariadb-it` run separately with Testcontainers: they include `MariaDbSmokeIT` and `MariaDbFullFlowIT` (FEFO, `FOR UPDATE` concurrency, cancellation and real Flyway). Run them with `-Dgroups=mariadb-it -DexcludedGroups=`; the commands and the fast-versus-integration split are documented in [docs/BUILD.md](docs/BUILD.md). GitHub Actions builds and runs these checks in isolated environments, including a dedicated MariaDB job.

## Project layout

| Path | Contents |
| --- | --- |
| `Backend/` | Spring Boot project: configuration, MVC controllers, REST API, services, entities, repositories and Flyway migrations |
| `Backend/src/main/java/cl/emporio/api/` | Versioned `/api/v1` API: controller, DTOs, RFC 7807 errors, reconciliation and OpenAPI configuration |
| `Backend/src/main/resources/db/migration/` | Versioned schema migrations (`V1__inventario.sql`, `V2__indices_y_paginacion.sql`, `V3__constraints_y_indices.sql`) |
| `Frontend/` | 18 Thymeleaf page templates, CSS, JavaScript and the SVG brand assets |
| `Escritorio/` | C# Windows Forms + WebView2 code, launchers and startup, backup and shutdown scripts |
| `verification/` | Independent Maven module that compiles `Backend` sources and runs the system tests on H2 or MariaDB |
| `docs/` | Architecture, ADRs, data model, build, deployment, observability and concurrency |
| `docs/adr/` | Six architecture decisions in MADR format |
| `.github/workflows/ci.yml` | Build, verification, coverage, MariaDB integration and Docker validation |
| `docker-compose.yml` and `Backend/Dockerfile` | Application and MariaDB startup with Docker Compose |
| `docker/observability/` | Prometheus, Grafana datasource and versioned dashboard (`observability` profile) |

## Scope and limitations

- Sales are **internal records**: they do not issue SII tax documents (boletas or facturas). The system is not a fiscal point of sale.
- It does not integrate scales, barcodes, purchase orders or partial returns. Cancellation returns the whole sale to its original lots.
- Sales, movements, warehouse, products and product history are paginated and filtered in SQL (20 rows per page, maximum 100) by text, date, status, type, quality or location depending on the screen; the `/api/v1` API uses `page`/`size` on the same queries. The CSV export and dashboard metrics still read the full catalog.
- The REST API covers reads, sales and reconciliation; catalog, warehouse and user administration happen in the web UI.
- One installation serves one business; locations are warehouse spots, not branches. The available roles are `ADMIN` and `VENTAS`.
- Observability is optional: the `observability` profile starts Prometheus and Grafana; without it there is no dashboard and the public health endpoint only reports `status`. Alerts are on-screen only (restock and expiry), with no external notifications.
- The desktop application is Windows-only: it depends on the local package, Java and the WebView2 Runtime. The web app itself can run on another operating system.
- The build requires clean SpotBugs and the JaCoCo threshold; MariaDB integration tests use Testcontainers and run in CI, not in the fast build.

Validation with the people who run the business, their catalog and their operating rules is still required before the system can be treated as the single record of truth.

## Documentation

- [Architecture](docs/ARCHITECTURE.md): context, containers, data model, flows and concurrency.
- [Data model](docs/MODELO-DE-DATOS.md): dictionary of every table and column.
- [Architecture decisions](docs/adr/): six ADRs in MADR format.
- [Build and tests](docs/BUILD.md): build, fast tests, MariaDB/Testcontainers and JaCoCo.
- [Observability](docs/OBSERVABILIDAD.md): Prometheus, Grafana, JVM/HTTP/business metrics and correlated logs.
- [Concurrency and benchmark](docs/CONCURRENCIA-Y-BENCHMARK.md): stress tests, invariants and measurements.
- [Case study](docs/CASE-STUDY.md): project walkthrough, decisions and results.
- [Security](docs/SEGURIDAD.md): threat model, controls, CSRF, login throttling and credential rotation.
- [Docker deployment](docs/DESPLIEGUE.md): variables, ports, backups and production.
- [Desktop application](docs/ESCRITORIO.md): building the Windows package and ZIP layout.
- [Contributing](CONTRIBUTING.md): local setup, change rules and the PR checklist.
- [Read me in Spanish](README.md): la misma descripción general en español.

## License and provenance

Code is distributed under the **MIT** license ([LICENSE](LICENSE)). The WebView2 libraries retain their original [licenses](Escritorio/dependencias/webview2/LICENSE.txt) and notices, and the business logo/brand is not conveyed with the code license. The original, unmodified published delivery remains at tag [v1.0.0](https://github.com/Sokir1/emporio-mvp/releases/tag/v1.0.0).

Portfolio repository: [Sokir1](https://github.com/Sokir1).

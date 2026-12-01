# Emporio · Sales, inventory and warehouse

![Java](https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white)
![Version](https://img.shields.io/badge/version-3.0.0-1f6feb)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-3.5.6-6DB33F?logo=springboot&logoColor=white)
![Thymeleaf](https://img.shields.io/badge/Thymeleaf-3.1-005F0F?logo=thymeleaf&logoColor=white)
![MariaDB](https://img.shields.io/badge/MariaDB-11.4-003545?logo=mariadb&logoColor=white)
![Docker](https://img.shields.io/badge/Docker-Compose-2496ED?logo=docker&logoColor=white)
[![CI](https://github.com/Sokir1/emporio-mvp/actions/workflows/ci.yml/badge.svg)](https://github.com/Sokir1/emporio-mvp/actions/workflows/ci.yml)
![License MIT](https://img.shields.io/badge/license-MIT-3c873a)

A sales, inventory and warehouse system for **Emporio Frutos Secos y Quesos / Comercializadora Ángel**, a food retailer in Ovalle, Chile. It records sales, decrements stock lot by lot under FEFO (first-expired, first-out), tracks expiry dates, quality holds and warehouse transfers, and keeps a durable audit trail for every stock change. The web UI is server-rendered with Thymeleaf. A Windows desktop shell (WinForms + WebView2) wraps that same web app and manages its local backend.

**Version 3.0** adds a versioned JSON API (`/api/v1`) documented with OpenAPI and Swagger UI, an ADMIN-only executive report with a reconciliation check and a formula-safe CSV export, an optional Prometheus + Grafana stack with a versioned dashboard, and a build that enforces architecture rules with ArchUnit, SpotBugs at zero and a JaCoCo coverage threshold. The stock rules are shared: the API and the screens are two facades over the same services.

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
5. **Every movement is audited.** Each receipt, transfer, adjustment, quality change, sale and cancellation writes a `Movement` row with lot, type, delta, actor, reason, timestamp and the related sale. It is written in the same transaction as the stock change, and `sum(movements.quantity) == lot.quantity` is checked by the reconciliation report.
6. **Units and rounding.** `kg` accepts up to three decimals; `unidad` requires whole quantities. Prices and totals are integer amounts in Chilean pesos. Quantities are stored as `DECIMAL(12,3)`, and a sale split across lots is rounded once per product, not once per line.

The full design is in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md); the table and column dictionary is in [docs/MODELO-DE-DATOS.md](docs/MODELO-DE-DATOS.md).

## What v3.0 adds

- **REST API with a contract.** `/api/v1` exposes the catalog, product detail, alerts, sales, movements, CSRF token and a stock reconciliation audit. It is a JSON facade over the same services the screens use, with RFC 7807 `ProblemDetail` errors, JSON 401/403 responses, session authentication and CSRF on writes. The OpenAPI document is served at `/v3/api-docs` and Swagger UI at `/swagger-ui.html`, both behind a session.
- **Executive report.** `/reportes/ejecutivo` (ADMIN) summarises sales for a date range, values inventory by location, groups lots expiring in 7/15/30 days and reconciles every lot against the signed sum of its movements. `/reportes/ejecutivo/csv` downloads the same report with UTF-8 BOM, `;` separators and cells whose first non-space character is `=`, `+`, `-` or `@` prefixed with an apostrophe, so a product named `=SUM(A1:A9)` cannot execute when the file is opened.
- **SQL pagination and filters everywhere.** Catalog, warehouse, movements, sales and product history paginate in the database through Spring Data `Pageable` — 20 rows by default, 100 maximum — with SQL filters by text, category, status, quality, expiry, payment method, type and date range. The templates render accessible pager controls that preserve the active filters, and an out-of-range page falls back to the last real page. `V2` and `V3` add the supporting indexes and `CHECK` constraints.
- **Commands and deterministic time.** `InventoryService` receives immutable records from `cl.emporio.service.command` (`ProductCommand`, `ReceiveLotCommand`, `SellCommand`, `TransferCommand`, `AdjustStockCommand`, `QualityChangeCommand`, `CancelSaleCommand`, `UserCommand`, …); `FormCommands` is the only bridge from MVC forms. `BusinessClock` is the single source of "today", and `Lot.isExpired(LocalDate)` receives that date instead of reading the JVM clock.
- **Observability.** Actuator exposes `health`, `metrics` and `prometheus`; the optional `observability` Compose profile starts Prometheus and Grafana with a versioned `emporio-inventario` dashboard, and Micrometer publishes HTTP, JVM and business metrics (sales created/cancelled, lots received, sellable lots, login lockouts). Logs carry a `requestId` and the authenticated user.
- **Quality gates that fail the build.** SpotBugs runs with `effort=Max`, `failOnError=true` and a small documented exclusion file; JaCoCo enforces at least 87% line and 83% instruction coverage; ArchUnit forbids `service`, `model` and `repository` from depending on `controller`, `web` or `api`.

## Architecture

```mermaid
flowchart LR
    subgraph Clients
        Browser[Web browser]
        Desktop[Emporio.exe / EmporioApp.exe<br/>WinForms + WebView2]
        HttpClient[HTTP client<br/>/api/v1]
    end

    subgraph App["Spring Boot application"]
        Security[Spring Security<br/>form login and roles]
        MVC[EmporioController<br/>Spring MVC]
        Api[ApiInventoryController<br/>REST /api/v1]
        Reports[ReportesController<br/>executive report]
        Views[Thymeleaf templates]
        Service[InventoryService<br/>transactional writes]
        Queries[InventoryQueries<br/>read models, pagination and filters]
        ReportSvc[ReportesService<br/>reporting and reconciliation]
        Repos[Spring Data JPA]
        Flyway[Flyway]
        Actuator[Actuator / Micrometer]
    end

    DB[(MariaDB 11.x)]

    Browser -->|HTTP| Security
    Desktop -->|HTTP 127.0.0.1| Security
    HttpClient -->|HTTP + session| Security
    Security --> MVC
    Security --> Api
    Security --> Reports
    Security --> Actuator
    MVC --> Views
    Reports --> Views
    MVC --> Service
    MVC --> Queries
    Api --> Service
    Api --> Queries
    Reports --> ReportSvc
    ReportSvc --> Repos
    MVC -.->|detail reads| Repos
    Service --> Repos
    Queries --> Repos
    Repos --> DB
    Flyway -->|creates and versions the schema| DB
    Prometheus[Prometheus / Grafana<br/>observability profile] -.->|scrape ADMIN| Actuator
```

Thymeleaf renders on the server: forms are `POST` requests protected by CSRF and successful writes answer with a redirect. The API is a second facade, not a parallel implementation: it deserialises JSON into the same commands and reads through the same queries. The desktop app does not reimplement the UI — it opens the same web app in WebView2 against the local backend. Flyway owns the schema (`V1`, `V2`, `V3`); Hibernate validates it (`ddl-auto=validate`).

## REST API and reports

The API shares the business rules with the screens and never writes stock on its own. Reads and sale creation require an authenticated session; reconciliation requires `ADMIN`; every write also requires the CSRF token from `GET /api/v1/csrf`, sent as `X-XSRF-TOKEN` or `_csrf`. Errors are `application/problem+json` with `type`, `title`, `status`, `detail`, `instance` and a stable `error` code; validation errors add an `errors` list.

| Endpoint | Access | What it returns |
| --- | --- | --- |
| `GET /api/v1/products?page=&size=&search=&category=&status=` | Session | Paginated catalog with physical, available, held and expired stock |
| `GET /api/v1/products/{id}` | Session | Product detail with its lots and availability |
| `GET /api/v1/alerts` | Session | Low-stock products and lots expiring within 14 days |
| `GET /api/v1/sales?page=&size=` | Session | Recent sales, newest first |
| `POST /api/v1/sales` | Session + CSRF | Registers a sale and decrements stock with FEFO |
| `GET /api/v1/movements?page=&size=` | Session | Paginated inventory movement audit |
| `GET /api/v1/reconciliation` | ADMIN | `sum(movements.quantity)` versus `lot.quantity` for every lot |
| `GET /api/v1/csrf` | Session | CSRF header name, parameter name and token for writes |

The contract is published by springdoc at `/v3/api-docs` (OpenAPI 3) and explored in Swagger UI at `/swagger-ui.html`; both require a session, and Swagger gets its own CSP that allows its inline styles without relaxing the strict CSP of the application screens.

```powershell
curl -c cookies.txt http://127.0.0.1:8080/login -o login.html
# copy the value of the _csrf input from login.html
curl -b cookies.txt -c cookies.txt -d "_csrf=<token>&username=admin&password=<password>" http://127.0.0.1:8080/login
curl -b cookies.txt "http://127.0.0.1:8080/api/v1/products?page=1&size=20"
```

`GET /reportes/ejecutivo` (ADMIN) shows the report for the selected period — the last 30 days by default: valid sales and revenue, product ranking, inventory valuation by location (sellable and physical) and lots expiring in 7/15/30-day windows. `GET /reportes/ejecutivo/csv` downloads it with `;` separators and the formula-injection guard described above. Both routes inherit the `/reportes/**` ADMIN rule from `SecurityConfig`.

## Running it

### Docker Compose (three commands)

```powershell
git clone https://github.com/Sokir1/emporio-mvp.git
cd emporio-mvp
docker compose up -d --build
```

Once `docker compose ps` reports the `app` service as `healthy`, open <http://127.0.0.1:8080>. Without a `.env` file the stack uses the known development credentials from `docker-compose.yml`; for your own keys, copy `.env.example` to `.env` before starting. The initial administrator is created at startup from `ADMIN_PASSWORD`. Variables, backups and production notes are covered in [docs/DESPLIEGUE.md](docs/DESPLIEGUE.md).

The observability stack is optional and does not change the default startup:

```powershell
docker compose --profile observability up -d --build
```

That adds Prometheus on <http://127.0.0.1:9090> and Grafana on <http://127.0.0.1:3000>, with the `emporio-inventario` dashboard already provisioned. Credentials come from `GRAFANA_ADMIN_USER` / `GRAFANA_ADMIN_PASSWORD`; Prometheus scrapes `/actuator/prometheus` every 15 seconds with an ADMIN HTTP Basic user and 15-day retention. The full guide is in [docs/OBSERVABILIDAD.md](docs/OBSERVABILIDAD.md).

**Memory budget:** the `app` service runs with `mem_limit: 512m` and the image pins the JVM sizing so it does not rub against that ceiling: `-XX:MaxRAMPercentage=35.0 -XX:InitialRAMPercentage=10.0 -XX:MaxMetaspaceSize=160m -XX:ReservedCodeCacheSize=64m`. Under authenticated traffic the measured RSS was **388 MiB** in the smoke run and **429.9 MiB** under a sustained **50 req/s** load, both inside 512 MB. Do not repeat `-XX:MaxRAMPercentage` in `JAVA_OPTS`: the command line wins over `JAVA_TOOL_OPTIONS` and the container limit stops being respected. Details are in [docs/DESPLIEGUE.md](docs/DESPLIEGUE.md).

**What has actually been verified:** the backend build with SpotBugs at zero, the `verification` fast suite with its coverage gate, and the tagged MariaDB suite with Testcontainers were run on the v3.0 integration line (see [Verification](#verification)). The Docker path needs Docker Desktop and is exercised with the commands in `docs/DESPLIEGUE.md`; the fast suite starts no containers.

### Manual Maven run

Requirements: JDK 21 or newer, a MariaDB 11.x instance, and the Maven Wrapper committed to the repository (Maven itself does not need to be installed). Create an `emporio` database with `utf8mb4` encoding and a user allowed to apply migrations and operate on it.

```powershell
.\mvnw.cmd -B -f Backend/pom.xml clean package

$env:DB_URL = 'jdbc:mariadb://127.0.0.1:3306/emporio'
$env:DB_USER = 'emporio_app'
$env:DB_PASSWORD = 'your_local_password'
$env:ADMIN_PASSWORD = 'pick_an_initial_password_of_12_or_more_characters'

java -jar Backend/target/emporio-3.0.0.jar
```

On Linux or macOS use `./mvnw` and `export` instead of `$env:`. Open <http://127.0.0.1:8080>; the initial username is `admin` and the password is the one you set in `ADMIN_PASSWORD`. That password is only used when creating the first account: if the database already has users, it does not replace an existing password. The initial administrator password must be between 12 characters and 72 bytes.

Flyway creates the schema, Hibernate validates it, and the application listens on `127.0.0.1:8080` by default. Credentials come from environment variables and are never committed to Git.

## Verification

### Fast suite (H2, no Docker)

```bash
./mvnw -B -f Backend/pom.xml clean verify
./mvnw -B -f verification/pom.xml clean verify
```

`Backend/pom.xml clean verify` compiles, packages and runs **SpotBugs** with `effort=Max` and `failOnError=true`: the analysis must stay at **0 bugs**, and any new finding breaks the build. `Backend/spotbugs-exclude.xml` only documents justified false positives (the injected `EntityManager`, a Spring-bound form field and the immutable API DTO lists).

`verification/pom.xml clean verify` compiles the real sources from `Backend/src/main/java`, loads the views from `Frontend` and runs the suite on in-memory H2. It needs neither MariaDB nor Docker. Verified result (2026-12-01, branch `mejoras-2026-11-30`): **276 tests, 0 failures, 0 errors** across **34 suites** and **105 analyzed classes**, with **90.87% line coverage** (1,682 of 1,851 lines), **88.37% instruction coverage** (11,229 of 12,707 instructions) and **68.47% branch coverage** (710 of 1,037 branches). The build **enforces 87% lines and 83% instructions**; the current values clear the gate. The report is written to `verification/target/site/jacoco/index.html`. The `mariadb-it` suite (5 tests) was not run in this verification because it requires Docker.

`ArchitectureRulesTest` runs four ArchUnit rules over all of `cl.emporio`: `service`, `model` and `repository` may not depend on `controller`, `web` or `api`; `model` may not depend on `service` or `repository`; and `api` may not reuse `controller` or `web`. A new class in any of those packages is covered without extra configuration.

### MariaDB 11.4 (Testcontainers)

```bash
./mvnw -B -f verification/pom.xml test -Dgroups=mariadb-it -DexcludedGroups=
```

The tagged suite starts `mariadb:11.4` with Testcontainers, applies the real Flyway migrations (`V1`, `V2`, `V3`) and validates the mapping with Hibernate. It currently runs **5 tests**: `MariaDbSmokeIT` (one sale end to end) and `MariaDbFullFlowIT` (Flyway `V1`–`V3`, the twelve V2/V3 indexes, multi-lot FEFO with rollback, eight concurrent sales in inverted order, cancellation and the movements invariant). It needs Docker and downloads the image once; the fast suite stays container-free.

To point the fast suite at an external MariaDB instead, use the `maria-test` profile with an **empty, dedicated** test database (the tests truncate inventory tables):

```powershell
$env:TEST_DB_URL = 'jdbc:mariadb://127.0.0.1:3307/emporio_test'
$env:TEST_DB_USER = 'emporio_test'
$env:TEST_DB_PASSWORD = 'your_test_password'

.\mvnw.cmd -f verification/pom.xml test -Dtest.profile=maria-test
```

GitHub Actions runs the build and the fast suite on Java 21 (plus Java 25 on pushes to `main`), publishes the JaCoCo report, runs the tagged MariaDB suite in its own job and builds the Docker image. The commands and the fast-versus-integration split are documented in [docs/BUILD.md](docs/BUILD.md).

## Project layout

| Path | Contents |
| --- | --- |
| `Backend/` | Spring Boot project: MVC controllers, REST API, services, entities, repositories and Flyway migrations |
| `Backend/src/main/java/cl/emporio/api/` | `/api/v1` controller, DTOs, RFC 7807 handler, reconciliation and OpenAPI configuration |
| `Backend/src/main/java/cl/emporio/service/command/` | Immutable service commands (`SellCommand`, `ReceiveLotCommand`, `ProductCommand`, …) |
| `Backend/src/main/resources/db/migration/` | `V1__inventario.sql`, `V2__indices_y_paginacion.sql`, `V3__constraints_y_indices.sql` |
| `Frontend/` | 18 Thymeleaf templates plus a shared layout (`layout.html`, 19 files), CSS, JavaScript and the SVG brand assets |
| `Escritorio/` | C# Windows Forms + WebView2 code, launchers and startup, backup and shutdown scripts |
| `verification/` | Independent Maven module that compiles `Backend` sources and runs the system tests on H2 or MariaDB |
| `docker/observability/` | Prometheus configuration, Grafana provisioning and the versioned `emporio-inventario` dashboard |
| `docs/` | Architecture, ADRs, data model, build, security, deployment, performance, observability, concurrency, desktop guide and the incident runbook |
| `docs/adr/` | Ten architecture decisions in MADR format (`0001`–`0010`) |
| `docs/RUNBOOK-INCIDENTES.md` | Incident response: verified restore, lock waits, stock reconciliation and credential rotation |
| `.github/workflows/ci.yml` | Build, coverage, MariaDB integration and Docker image validation |
| `docker-compose.yml` and `Backend/Dockerfile` | Application and MariaDB startup, plus the optional observability profile |

## Scope and limitations

- Sales are **internal records**: they do not issue SII tax documents (boletas or facturas). The system is not a fiscal point of sale.
- It does not integrate scales, barcodes, purchase orders or partial returns. Cancellation returns the whole sale to its original lots.
- Listings paginate in SQL (20 per page, 100 maximum) with filters by text, category, status, quality, expiry, payment method, type and date range; the API uses `page`/`size` over the same queries. The CSV export and dashboard metrics still resolve over the full catalog.
- The REST API covers read operations, sale creation and reconciliation; catalog, warehouse and user administration remain web-only.
- One installation serves one business; locations are warehouse spots, not branches. The available roles are `ADMIN` and `VENTAS`.
- Observability is optional: the `observability` profile starts Prometheus and Grafana; without it there is no dashboard, the public health endpoint exposes only `status`, and alerts remain on-screen (restock and expiry) with no external notifications.
- The desktop application is Windows-only: it depends on the local package, Java and the WebView2 Runtime. The web app itself can run on another operating system.
- The build requires SpotBugs at zero and the JaCoCo threshold; the MariaDB integration tests use Testcontainers and run in CI, not in the fast build.
- The API has no distributed tracing and no Alertmanager rules; `requestId` correlates logs, not cross-process traces.

Validation with the people who run the business, their catalog and their operating rules is still required before the system can be treated as the single record of truth.

## Documentation

- [Architecture](docs/ARCHITECTURE.md): context, containers, data model, flows, layers and concurrency.
- [Data model](docs/MODELO-DE-DATOS.md): dictionary of every table and column.
- [Architecture decisions](docs/adr/): ten ADRs in MADR format (`0001`–`0010`).
- [Incident runbook](docs/RUNBOOK-INCIDENTES.md): severity levels, verified restore, `SELECT ... FOR UPDATE` waits, stock reconciliation and credential rotation.
- [Build and tests](docs/BUILD.md): build, fast tests, MariaDB/Testcontainers, JaCoCo and SpotBugs.
- [Performance and pagination](docs/RENDIMIENTO.md): SQL pagination, indexes, V3 constraints and query counts.
- [Observability](docs/OBSERVABILIDAD.md): Actuator, Prometheus, Grafana, metrics and correlated logs.
- [Concurrency and benchmark](docs/CONCURRENCIA-Y-BENCHMARK.md): stress scenarios, invariants and measurements.
- [Security](docs/SEGURIDAD.md): threat model, controls, CSRF, login throttling and credential rotation.
- [Docker deployment](docs/DESPLIEGUE.md): variables, ports, backups and production.
- [Desktop application](docs/ESCRITORIO.md): building the Windows package and ZIP layout.
- [Engineering case study](docs/CASE-STUDY.md): the decisions behind the code, with tests as evidence.
- [Contributing](CONTRIBUTING.md): local setup, change rules and the PR checklist.

## License and provenance

Code is distributed under the **MIT** license ([LICENSE](LICENSE)). The WebView2 libraries retain their original [licenses](Escritorio/dependencias/webview2/LICENSE.txt) and notices, and the business logo/brand is not conveyed with the code license. The original, unmodified published delivery remains at tag [v1.0.0](https://github.com/Sokir1/emporio-mvp/releases/tag/v1.0.0).

Portfolio repository: [Sokir1](https://github.com/Sokir1).

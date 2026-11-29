# Emporio · Sales, inventory and warehouse

![Java](https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-3.5.6-6DB33F?logo=springboot&logoColor=white)
![Thymeleaf](https://img.shields.io/badge/Thymeleaf-3.1-005F0F?logo=thymeleaf&logoColor=white)
![MariaDB](https://img.shields.io/badge/MariaDB-11.4-003545?logo=mariadb&logoColor=white)
![Docker](https://img.shields.io/badge/Docker-Compose-2496ED?logo=docker&logoColor=white)
[![CI](https://github.com/Sokir1/emporio-mvp/actions/workflows/ci.yml/badge.svg)](https://github.com/Sokir1/emporio-mvp/actions/workflows/ci.yml)
![License MIT](https://img.shields.io/badge/license-MIT-3c873a)

A sales, inventory and warehouse system for **Emporio Frutos Secos y Quesos / Comercializadora Ángel**, a food retailer in Ovalle, Chile. It records sales, decrements stock lot by lot under FEFO (first-expired, first-out), tracks expiry dates, quality holds and warehouse transfers, and keeps a durable audit trail for every stock change. The web UI is server-rendered with Thymeleaf. A Windows desktop shell (WinForms + WebView2) wraps that same web app and manages its local backend.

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
        Views[Thymeleaf templates]
        Service[InventoryService<br/>transactional writes]
        Queries[InventoryQueries<br/>read models]
        Repos[Spring Data JPA]
        Flyway[Flyway]
    end

    DB[(MariaDB 11.x)]

    Browser -->|HTTP| Security
    Desktop -->|HTTP 127.0.0.1| Security
    Security --> MVC
    MVC --> Views
    MVC --> Service
    MVC --> Queries
    MVC -.->|direct reads| Repos
    Service --> Repos
    Queries --> Repos
    Repos --> DB
    Flyway -->|creates and versions the schema| DB
```

Thymeleaf renders on the server: forms are `POST` requests protected by CSRF and successful writes answer with a redirect. There is no separate REST API. The desktop app does not reimplement the UI — it opens the same web app in WebView2 against the local backend. Flyway owns the schema; Hibernate validates it (`ddl-auto=validate`).

## Running it

### Docker Compose (three commands)

```powershell
git clone https://github.com/Sokir1/emporio-mvp.git
cd emporio-mvp
docker compose up -d --build
```

Once `docker compose ps` reports the `app` service as `healthy`, open <http://127.0.0.1:8080>. Without a `.env` file the stack uses the known development credentials from `docker-compose.yml`; for your own keys, copy `.env.example` to `.env` before starting. The initial administrator is created at startup from `ADMIN_PASSWORD`. Variables, backups and production notes are covered in [docs/DESPLIEGUE.md](docs/DESPLIEGUE.md).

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
.\mvnw.cmd -f verification/pom.xml verify
```

The `verification` module compiles the real sources from `Backend/src/main/java`, loads the views from `Frontend`, and runs the test suite against in-memory H2; it needs neither MariaDB nor Docker. It leaves the JaCoCo coverage report at `verification/target/site/jacoco/index.html`.

To run the same tests against MariaDB, point the variables at an **empty, dedicated** test database (the tests truncate inventory tables):

```powershell
$env:TEST_DB_URL = 'jdbc:mariadb://127.0.0.1:3307/emporio_test'
$env:TEST_DB_USER = 'emporio_test'
$env:TEST_DB_PASSWORD = 'your_test_password'

.\mvnw.cmd -f verification/pom.xml test -Dtest.profile=maria-test
```

Integration tests tagged `mariadb-it` use Testcontainers and run separately; the commands and the fast-versus-integration split are documented in [docs/BUILD.md](docs/BUILD.md). GitHub Actions builds and runs these checks in isolated environments.

## Project layout

| Path | Contents |
| --- | --- |
| `Backend/` | Spring Boot project: configuration, controllers, services, entities, repositories and Flyway migrations |
| `Backend/src/main/resources/db/migration/` | Versioned schema migrations (`V1__inventario.sql`, `V2__indices_y_paginacion.sql`) |
| `Frontend/` | 16 Thymeleaf page templates plus a shared layout, CSS, JavaScript and the SVG brand assets |
| `Escritorio/` | C# Windows Forms + WebView2 code, launchers and startup, backup and shutdown scripts |
| `verification/` | Independent Maven module that compiles `Backend` sources and runs the system tests on H2 or MariaDB |
| `docs/` | Architecture, ADRs, data model, build, deployment and desktop guide |
| `docs/adr/` | Six architecture decisions in MADR format |
| `.github/workflows/ci.yml` | Continuous build and verification |
| `docker-compose.yml` and `Backend/Dockerfile` | Application and MariaDB startup with Docker Compose |

## Scope and limitations

- Sales are **internal records**: they do not issue SII tax documents (boletas or facturas). The system is not a fiscal point of sale.
- It does not integrate scales, barcodes, purchase orders or partial returns. Cancellation returns the whole sale to its original lots.
- Some listings remain capped rather than fully paginated: the sales screen shows the latest 100 records, the movements screen the latest 200, and product history the latest 100. The rest remains in MariaDB.
- One installation serves one business; locations are warehouse spots, not branches. The available roles are `ADMIN` and `VENTAS`.
- There is no metrics dashboard or provisioned observability stack, and alerts are on-screen only (restock and expiry), with no external notifications.
- The desktop application is Windows-only: it depends on the local package, Java and the WebView2 Runtime. The web app itself can run on another operating system.
- Test coverage is still expanding; there is no coverage threshold that fails the build.

Validation with the people who run the business, their catalog and their operating rules is still required before the system can be treated as the single record of truth.

## Documentation

- [Architecture](docs/ARCHITECTURE.md): context, containers, data model, flows and concurrency.
- [Data model](docs/MODELO-DE-DATOS.md): dictionary of every table and column.
- [Architecture decisions](docs/adr/): six ADRs in MADR format.
- [Build and tests](docs/BUILD.md): build, fast tests, MariaDB/Testcontainers and JaCoCo.
- [Security](docs/SEGURIDAD.md): threat model, controls, CSRF, login throttling and credential rotation.
- [Docker deployment](docs/DESPLIEGUE.md): variables, ports, backups and production.
- [Desktop application](docs/ESCRITORIO.md): building the Windows package and ZIP layout.
- [Contributing](CONTRIBUTING.md): local setup, change rules and the PR checklist.

## License and provenance

Code is distributed under the **MIT** license ([LICENSE](LICENSE)). The WebView2 libraries retain their original [licenses](Escritorio/dependencias/webview2/LICENSE.txt) and notices, and the business logo/brand is not conveyed with the code license. The original, unmodified published delivery remains at tag [v1.0.0](https://github.com/Sokir1/emporio-mvp/releases/tag/v1.0.0).

Portfolio repository: [Sokir1](https://github.com/Sokir1).

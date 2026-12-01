# Engineering case study: Emporio

**A lot-tracked sales and inventory system for a real food retailer in Ovalle, Chile.**

Emporio is a complete web application for *Emporio Frutos Secos y Quesos / Comercializadora Ángel*, a small retailer selling dried fruit, cheese, seeds and dehydrated goods. It provides lot-level inventory, FEFO consumption, auditable stock movements and a Windows desktop package that runs entirely on the shop's own PC. Version 3.0 adds a versioned REST API, an executive report with a reconciliation check, an optional Prometheus/Grafana stack and a build that enforces architecture rules, static analysis and coverage.

This document is written for technical reviewers. Every class, method, test and file path cited here exists in the repository (updated 2026-12-01 on `mejoras-2026-11-30`); the design documents and ADRs are linked at the end.

| | |
| --- | --- |
| **Role** | End-to-end delivery — domain modelling, backend, web UI, REST API, tests, packaging, deployment |
| **Stack** | Java 21, Spring Boot 3.5.6, Spring MVC + Thymeleaf, Spring Data JPA/Hibernate, Flyway, MariaDB 11.4, springdoc OpenAPI, Actuator/Micrometer, Prometheus + Grafana, Docker Compose, C# WinForms + WebView2 |
| **Scale** | Single business, two roles, eight domain tables, three Flyway migrations, eight API operations |
| **Verification** | Independent Maven module compiling the real backend sources; 276-test H2 fast suite; security-hardening, stress and MariaDB full-flow suites; ArchUnit; SpotBugs at zero; JaCoCo gate; GitHub Actions |
| **Docs** | `README.en.md`, `docs/ARCHITECTURE.md`, `docs/RENDIMIENTO.md`, `docs/OBSERVABILIDAD.md`, `docs/CONCURRENCIA-Y-BENCHMARK.md`, `docs/SEGURIDAD.md`, ten MADR ADRs |

---

## 1. The problem

The business sells perishable goods that arrive in **lots**, not as a single undifferentiated stock number. Two lots of the same cheese can have different suppliers, costs and expiry dates, and may sit in different warehouse locations. A sale of 1.5 kg of almonds can consume two or three lots. Money is handled in whole Chilean pesos, while quantities are weighed to the gram.

That combination creates failure modes that a spreadsheet handles badly:

- **Expiry waste.** If stock leaves in receipt order or by convenience, older lots stay on the shelf and expire. The business needs first-expired, first-out consumption and visibility of what is about to expire.
- **Phantom stock.** A single quantity per product hides lots that are expired, on quality hold, or in another location. Sellable stock must be computed from eligible lots, not from a total.
- **Concurrent oversell.** Two people can sell the last unit at the same time from two tabs or two PCs. The system must not allow negative stock or double-sell the same lot.
- **Unexplained corrections.** When a physical count differs from the system, the correction must be attributable to a person, with a reason and a timestamp. "The number changed" is not an audit trail.
- **No cloud dependency.** The shop needs the system to start from a desktop icon on a Windows PC, with its own database and runtime, and keep working on a local network.

The scope was deliberately narrow: record internal sales, manage lot-level stock, and make every change explainable. Emporio is **not** a fiscal point of sale: it does not issue SII tax documents, and it does not integrate scales, barcodes or purchase orders. Those exclusions are stated in the README and enforced by the absence of features, not by configuration.

---

## 2. Constraints that shaped the design

| Constraint | Consequence in the code |
| --- | --- |
| One business, LAN/local deployment | Form login and server sessions, no multi-tenant model; the JSON API is authenticated and scoped to the same installation |
| Shop staff, not developers | Server-rendered Thymeleaf pages, Spanish UI, explicit validation messages, one desktop icon |
| Windows PC with no Java/MariaDB installed | Portable desktop package with bundled JRE and MariaDB, managed by `Escritorio/Emporio.ps1` |
| Two roles only | `ADMIN` and `VENTAS`, declared as explicit route rules in `SecurityConfig`; API writes inherit the same session and CSRF |
| Correctness over throughput | Pessimistic per-product locking rather than optimistic retries (`docs/adr/0002-jpa-con-bloqueo-pesimista.md`) |
| Schema must be reproducible | Flyway owns the schema; Hibernate only validates (`ddl-auto=validate`) |
| No test dependencies in the shipped jar | A separate `verification/` Maven module compiles the production sources (`docs/adr/0006-modulo-de-verificacion-independiente.md`) |
| Data and UI grow | SQL pagination and filters on every listing, with 20 rows per page and a 100-row cap |
| One rule set, two entry points | MVC forms and `/api/v1` both call the same `InventoryService` commands and `InventoryQueries` reads |

The resulting runtime is intentionally small: a browser, the desktop shell or an HTTP client talks to Spring Security, which routes to the MVC controllers (Thymeleaf views) or the JSON API. `InventoryService` owns stock writes, `InventoryQueries` owns read models, `ReportesService` owns reporting, and JPA talks to MariaDB. There is no SPA, and the API is a second facade over the same services rather than a parallel implementation.

---

## 3. Challenge 1 — FEFO allocation with exact money

### What needed to be true

A sale must consume the lot that expires soonest, must never consume an expired, held or zero-quantity lot, and must produce a total that equals the sum of its sale lines to the peso. Splitting a weighed sale across lots is where naive implementations lose or invent money through per-line rounding.

### How it works

`InventoryService.sell` (in `Backend/src/main/java/cl/emporio/service/InventoryService.java`) does the following inside one transaction:

1. **Eligibility.** For the selected location it keeps lots where `available(lot, today)` is true: quantity greater than zero, quality `APTO`, and expiry null or not before today (`InventoryService.available`). A lot expiring today is still sellable; an expired one is not.
2. **FEFO ordering.** Eligible lots are sorted by `expiresOn` ascending with nulls last, then by `receivedOn`, then by id:

   ```java
   Comparator.comparing((Lot l) -> l.expiresOn, Comparator.nullsLast(Comparator.naturalOrder()))
       .thenComparing(l -> l.receivedOn)
       .thenComparing(l -> l.id)
   ```

3. **Stock check before consuming stock.** The eligible quantities are summed and compared with the requested quantity. If stock is short, the service throws `BusinessException` before creating a sale line or touching a lot; the exception rolls back the whole transaction, including the sale header that was saved to obtain an id.
4. **One rounding per product.** The product subtotal is `quantity × salePrice`, scaled once with `HALF_UP`. Each intermediate line uses `DOWN`, and the **last** line receives the remaining residue (`productSubtotal - allocated`). This guarantees `sum(line.subtotal) == sale.total` without distributing rounding error across lines.
5. **Audit.** Every consumed tranche writes a `SaleLine` and a negative `VENTA` movement in the same transaction.

### Evidence

`verification/src/test/java/cl/emporio/FefoAllocationTest.java`:

- `ventaConsumePrimeroElLoteQueVenceAntesAunqueSeHayaRecibidoDespues` — a lot received earlier but expiring later is consumed second; the sale lines are asserted in FEFO order.
- `lotesVencidosRetenidosYEnCeroQuedanFueraDelStockVendible` — expired, held and zeroed lots keep their quantity while the eligible lot is consumed.
- `ventaRepartidaEnDosLotesConservaTotalYSubtotales` — 1.5 kg at $1,001 totals **$1,502** (rounded once), with lines of $1,001 and $501.
- `ventaRepartidaEnTresLotesNoPierdeElResiduoDeRedondeo` — 0.333 + 0.333 + 0.334 kg produces lines of $333, $333 and **$335**, total $1,001.
- `ventaQueSuperaElStockNoCambiaNingunLote` — after a failed oversell, lot quantity, sale count, line count and movement count are unchanged.

`InventoryTest.fefoConsumesNearestExpiryAndRoundsOncePerProduct` covers the same invariant through the Spring context.

### Why it matters

The business sells by weight. A cent-level drift per line would not crash anything — it would silently make daily totals disagree with the sum of receipts. Doing the rounding once per product, and assigning the residue to the last tranche, keeps both the customer-facing total and the accounting lines exact.

---

## 4. Challenge 2 — Deadlock-free pessimistic locking

### What needed to be true

Two concurrent sales must not oversell the last unit, and a sale spanning several products must not deadlock against another sale that touches the same products in a different order. Doing this in JVM memory would only work for one instance and would not protect the database.

### How it works

- **Row lock, database as arbiter.** `ProductRepository.lockById` is annotated `@Lock(LockModeType.PESSIMISTIC_WRITE)`; Hibernate emits `SELECT ... FOR UPDATE`, and MariaDB holds the row lock until commit or rollback. The transaction runs at `READ_COMMITTED` (`spring.datasource.hikari.transaction-isolation=TRANSACTION_READ_COMMITTED`).
- **Lock the product, not the lot.** Lots are read *after* the product lock is held, so the second transaction sees the first transaction's committed lot quantities rather than a stale read.
- **Total lock order.** In `sell`, requested products are merged into a `TreeMap<Long, BigDecimal>`, which both deduplicates repeated products and iterates in ascending id order. Locks are acquired in that order. Cancellation does the same with the distinct product ids of its lines.
- **One funnel for all writes.** Receipt, transfer, adjustment, quality change, sale and cancellation all go through `InventoryService.lockProduct` before reading or writing lots. No controller or API handler writes stock directly.
- **No circular wait.** A sale locks only products, in ascending id order. A cancellation locks the sale row first and then the products, also in ascending order. The two acquisition graphs cannot form a cycle between them.

### Evidence

`verification/src/test/java/cl/emporio/ConcurrencyTest.java`:

- `bloqueaCadaProductoUnaVezYEnOrdenAscendenteDeId` — a sale listing product 20 before product 5 still calls `lockById(5)` then `lockById(20)`, verified with Mockito `InOrder`, and calls `lockById` exactly twice for three requested lines.
- `dosVentasPorElMismoStockNoDejanCantidadNegativa` — the first sale drains the lot; the second fails with `Stock insuficiente`, and the lot quantity remains zero.

`InventoryTest.simultaneousSalesCannotOversell` is the integration-level check: two threads wait on a `CountDownLatch`, both attempt to sell the last unit, and the test requires exactly one success (`containsExactlyInAnyOrder(true, false)`), one persisted sale, and zero remaining stock. `StressConcurrencyTest` and `MariaDbFullFlowIT` raise the thread count and run the same rule against H2 and MariaDB 11.4 — see §12 and §13.

### Tradeoffs

The lock is deliberately coarse: two sales of the same product in different locations serialize even when they consume different lots. There is no `@Version`, no automatic retry, and no configured lock timeout. That is a conscious correctness-first choice documented in ADR 0002; the follow-up is to measure contention before adopting per-lot locks or bounded retries.

---

## 5. Challenge 3 — Atomic reversal and the Hibernate refresh/flush nuance

### What needed to be true

Cancelling a sale must return every line to its original lot, write an `ANULACIÓN` movement per line, mark the sale cancelled with a reason, and never restore stock twice. It must remain correct even if two sale lines point at the *same* lot — a case the code comments call out explicitly.

### How it works

`InventoryService.cancelSale`:

1. Locks the sale row with `SaleRepository.lockById` (`PESSIMISTIC_WRITE`), then rejects an already-cancelled sale or a blank reason.
2. Loads the sale lines and locks their distinct product ids in ascending order.
3. For each line: `em.refresh(line.lot)` reloads the lot from the database, adds the line quantity back, writes the `ANULACIÓN` movement, and calls `em.flush()`.
4. Sets `cancelled = true` and stores `cancellationReason`.

The `refresh`/`flush` pair is the subtle part. Hibernate's first-level cache may hand the same managed `Lot` instance to two lines. Without `refresh`, the second line could operate on stale in-memory state. Without `flush`, the first line's increment might still be pending when the next `refresh` discards it. Refreshing from the database and flushing each increment makes repeated lines against the same lot accumulate correctly instead of overwriting one another.

### Evidence

`verification/src/test/java/cl/emporio/SaleCancellationTest.java`:

- `anulacionDevuelveCantidadesALosLotesOriginales` — a sale that consumed 2 units from one lot and 1 from another restores 2 and 3, leaves exactly two `ANULACIÓN` movements totalling 3, and stamps actor, reason and sale id on each.
- `anularDosVecesFalla` — the second cancellation fails with "ya está anulada"; stock stays restored once and only one movement exists.
- `anularExigeMotivo` — a blank reason fails before any lot is touched; the sale remains active and no movement is written.

`InventoryTest.cancellationRestoresOriginalLotsExactlyOnce` adds the dashboard check: today's sales total returns to zero after cancellation. `StressConcurrencyTest.concurrentDoubleCancellationRestoresStockOnce` fires twelve cancellations of the same sale and requires exactly one success and eleven business exceptions — see §12.

### Scope boundary

Cancellation is whole-sale only. Partial returns are explicitly out of scope for this version; the README and the domain tests both state that. Adding partial returns would require a returns model, not a tweak to `cancelSale`.

---

## 6. Challenge 4 — Verification as an independent module

### What needed to be true

The repository publishes the final production sources. Reviewers must be able to prove that *those* sources compile and that the inventory rules hold, without adding test dependencies or test configuration to the shippable Spring Boot artifact.

### How it works

`verification/` is a separate Maven module whose `pom.xml` points at the real sources:

```xml
<sourceDirectory>${project.basedir}/../Backend/src/main/java</sourceDirectory>
```

It also takes `../Backend/src/main/resources` and `../Frontend` as resources, so Flyway migrations and Thymeleaf templates are the real ones. The module declares its own test dependencies (H2, Spring Boot Test, Security Test, Testcontainers, Awaitility, ArchUnit), which never reach the backend jar.

Two execution modes:

- **Fast suite (default)** — `application-test.properties` uses H2 in `MODE=MariaDB` with `ddl-auto=create-drop` and Flyway disabled. No Docker, no external database. Run with `./mvnw -f verification/pom.xml verify`; JaCoCo writes `verification/target/site/jacoco/index.html`.
- **Real MariaDB** — `MariaDbSmokeIT` and `MariaDbFullFlowIT` are tagged `mariadb-it`, excluded from the fast build. They start a `mariadb:11.4` Testcontainer, inject the JDBC URL with `@DynamicPropertySource`, enable Flyway and set `ddl-auto=validate`. The smoke test verifies a single sale (product, location and a 10 kg lot; a 0.250 kg sale for **$250**; stock at **9.750 kg**; one sale line and one `VENTA` movement, checked with `JdbcTemplate`). The full-flow suite goes further: Flyway `V1`–`V3`, the twelve V2/V3 indexes, multi-lot FEFO with rollback, eight concurrent sales in inverted order, and cancellation across three lots — see §13.

The module is also the home of the quality gates. `verify` runs `jacoco:check` with a bundle rule of **87% lines and 83% instructions**; `ArchitectureRulesTest` runs four ArchUnit rules over the whole `cl.emporio` package; and `Backend/pom.xml verify` runs SpotBugs with `failOnError=true`. In the 2026-11-30 run (`main` @ `5992845`) the fast suite reports **271 tests across 34 suites and 104 analyzed classes**, with **90.63% line coverage** (1,645/1,815), **88.05% instruction coverage** (11,037/12,535) and **67.92% branch coverage** (684/1,007). The MariaDB tag adds **5 tests**.

### Evidence

- `verification/pom.xml` — relative `sourceDirectory`, resource directories, JaCoCo `check`, surefire includes, `groups`/`excludedGroups` properties, ArchUnit dependency.
- `verification/src/test/resources/application-test.properties` — H2 profile.
- `verification/src/test/java/cl/emporio/web/MariaDbSmokeIT.java` — Testcontainers + Flyway smoke assertions.
- `verification/src/test/java/cl/emporio/web/MariaDbFullFlowIT.java` — full FEFO, concurrency and cancellation flow against MariaDB 11.4.
- `Backend/spotbugs-exclude.xml` — the small, documented exclusion list.
- `.github/workflows/ci.yml` — four jobs: build/verify (Java 21, plus Java 25 on pushes), coverage publication, a MariaDB integration job that runs `docker info` and the tagged suite, and a Docker image build that runs on pushes to `main`.

### Tradeoffs

The module duplicates dependency declarations and uses repository-relative paths, so versions must be kept in sync with `Backend/pom.xml`. That cost is documented in ADR 0006 and is accepted in exchange for testing the exact sources that ship.

---

## 7. Challenge 5 — SQL pagination and filters on every listing

### What needed to be true

The first release rendered listings from in-memory lists: the catalog loaded every product and lot and grouped in Java, the movement screen loaded the latest 200 rows and filtered in Java, the sales screen was capped at 100, product history at 100, and each row resolved `lot → product → location` with extra queries. With 50,000 movements and 20,000 sales the screens still worked, but they paid for rows the user would never see. Pagination had to move into SQL, cover every listing, and keep the HTML contract (`rows`, `sales`, `movements`, `lots`) that the templates already used.

### How it works

- **A page contract, not a new UI.** `InventoryQueries.Pagina<T>` is a record with `items`, a 1-based `page`, `size`, `total`, `totalPages` and helpers `hayAnterior()`, `haySiguiente()`, `desde()` and `hasta()`. The controller always adds `pagina` to the model, and the templates render accessible previous/next controls that preserve the active filters.
- **Spring Data `Pageable` everywhere.** `ventas`, `movimientos`, `historialProducto`, `productos` and `lotes` build a `PageRequest`: page 1 by default, 20 rows by default, 100 maximum. A requested page beyond the end is served as the last real page instead of an empty table.
- **Filters in SQL.** Sales accept `q`, `status`, `payment`, `desde` and `hasta`; movements accept `q`, `kind`, `desde` and `hasta`; products accept `q`, `category` and `status`; warehouse accepts `q`, `locationId`, `quality` and `expiry`; product history accepts `q`, `kind`, `desde` and `hasta`. Sort orders are whitelisted per screen; unknown values fall back to the default.
- **Two-phase movement query.** Without filters, the repository first selects only the page's ids with the requested order and limit, then loads those rows with `@EntityGraph(lot, lot.product, lot.location, sale)`. MariaDB never sorts the full history to return 20 rows. With filters, a single paginated query does the work.
- **Aggregates per page.** Product stock is computed with one aggregate query for the page's product ids instead of loading every lot. The warehouse query fetches `product`, `location` and `supplier` through an entity graph.
- **Schema support.** `V2__indices_y_paginacion.sql` adds eight indexes for FEFO, warehouse, sale detail, movement history, catalog and cancelled-sale queries. `V3__constraints_y_indices.sql` adds the four remaining indexes and the domain `CHECK` constraints. The list is in `docs/RENDIMIENTO.md`.

### Evidence

`verification/src/test/java/cl/emporio/`:

- `PaginationQueryTest` (3 tests) exercises page 0, out-of-range pages, combined filters, date ranges, quality/expiry filters and the 100-row cap in the query layer.
- `PaginationWebTest` (4 tests) checks that the rendered previous/next links preserve search, status, type, quality and expiry filters, and that an out-of-range page falls back to the last one.
- `RendimientoTest` (3 tests) measures SQL statements per render with Hibernate statistics and asserts the page count.

`docs/RENDIMIENTO.md` records the before/after measurements. In the H2 test scenario, `/movimientos` went from 62 SQL statements per render to 2, `/productos` from 25 to 4 and `/bodega` from 25 to 3. Against MariaDB 11.4 with 50,000 movements, `/movimientos?page=1&size=20` had a median of 153 ms with 4 statements, and `/ventas?page=1&size=20` a median of 82 ms.

### Tradeoffs

The CSV export and the dashboard metrics still resolve over the full catalog (`queries.stock()`), because they need aggregate totals rather than a page. That is a deliberate boundary: pagination optimises the HTML and API reads, not every aggregate. Cursor pagination and cached dashboard metrics are the next step if the catalogue grows.

---

## 8. Challenge 6 — Command records and dependency rules that fail the build

### What needed to be true

`InventoryService` originally received the MVC `Forms` classes directly. That made the service depend on `cl.emporio.controller` — the dependency arrow pointed backwards from the domain to the web layer — and there was no automated guard against the next violation. The service also had to stop reading `LocalDate.now()` inside the domain.

### How it works

- **Immutable commands.** `Backend/src/main/java/cl/emporio/service/command/` contains twelve records: `ProductCommand`, `LocationCommand`, `SupplierCommand`, `ReceiveLotCommand`, `TransferCommand`, `AdjustStockCommand`, `QualityChangeCommand`, `SellCommand`, `SaleLineInput`, `CancelSaleCommand`, `UserCommand` and `PasswordChangeCommand`. `SellCommand` defensively copies its line list into an unmodifiable view, so a caller cannot mutate a sale after it is submitted.
- **One mapping point.** `FormCommands` in the controller package is the only class that knows both `Forms` and the commands. `EmporioController` keeps Bean Validation on the forms and calls `FormCommands.product`, `.receive`, `.user`, `.passwordChange`, etc.; `Bootstrap` builds a `UserCommand` directly. `InventoryService` imports only `cl.emporio.service.command`.
- **Validation stays in the domain.** The records carry data; `InventoryService` still rejects null categories, invalid quality states, unsupported payment methods and unknown roles. `CommandValidationTest` proves that the service — not the transport — owns those rules, and `CommandMappingTest` proves the forms keep their values across the mapping.
- **Deterministic time.** `BusinessClock` (zone `America/Santiago`) is injected into services, queries, reports, metrics and tests. `Lot.isExpired(LocalDate today)` now receives that date instead of calling `LocalDate.now()`, with `Objects.requireNonNull`; "a lot expiring today is still sellable" is tested with a fixed clock. The templates receive `today` in the model.
- **ArchUnit rules.** `ArchitectureRulesTest` (four `@ArchTest` rules) fails the build if `service`, `model` or `repository` depend on `controller`, `web` or `api`; if `model` depends on `service` or `repository`; or if `api` reuses `controller`/`web`. The rules scan all of `cl.emporio`, so new classes are covered automatically.

### Evidence

- `verification/src/test/java/cl/emporio/CommandValidationTest.java` — four tests for null category, quality, payment method and role.
- `verification/src/test/java/cl/emporio/web/CommandMappingTest.java` — three tests: form mapping, actor/date propagation, and `SellCommand`'s defensive copy.
- `verification/src/test/java/cl/emporio/LotExpirationTest.java` — four tests with a fixed clock: domain/service/query date, today's expiry is sellable, yesterday's is not, and reception rejects an already-expired lot.
- `verification/src/test/java/cl/emporio/ArchitectureRulesTest.java` — four ArchUnit rules, reported as four tests in the suite.

### Tradeoffs

The command records add a mapping layer and duplicate field names between `Forms` and the service boundary. That is the point: the duplication marks the transport boundary, and the ArchUnit rules keep the dependency direction honest. The rules are package-based, so a deliberate exception needs a rewrite of the rule, not an annotation.

---

## 9. Challenge 7 — A versioned JSON API that reuses the domain

### What needed to be true

The shop and its integrations needed a stable, documented way to read stock, create a sale and audit reconciliation without scraping HTML. The API had to share the FEFO and locking rules with the screens, return machine-readable errors, and never become a second implementation that drifts.

### How it works

- **Facade, not fork.** `ApiInventoryController` (`/api/v1`) injects the same `InventoryQueries` and `InventoryService`. A sale is deserialised into `SaleLineInput` records and executed as `inventory.sell(new SellCommand(...))`; the API does not touch lots or write stock itself.
- **Eight operations.** `GET /products`, `GET /products/{id}`, `GET /alerts`, `GET /sales`, `POST /sales`, `GET /movements`, `GET /reconciliation` and `GET /csrf`. Reads and sale creation require an authenticated session; reconciliation requires `ADMIN`; `POST /sales` requires the CSRF token.
- **RFC 7807 errors.** `ApiExceptionHandler` is scoped to `cl.emporio.api` and runs at highest precedence, so MVC advices never return HTML to a JSON client. It maps business rules to `422`, missing resources to `404`, unique-key conflicts to `409`, validation and malformed bodies to `400`, and method/parameter errors to `400`/`405`, all as `application/problem+json` with `type`, `title`, `status`, `detail`, `instance` and a stable `error` code. Validation errors add an `errors` list.
- **JSON security responses.** `ApiAuthenticationEntryPoint` and `ApiAccessDeniedHandler` return JSON `401`/`403` for `/api/v1` instead of redirecting to the login page; the browser keeps its redirects and access-denied page.
- **CSRF for writes.** `GET /api/v1/csrf` returns the header name (`X-XSRF-TOKEN`), the parameter name and the token; the same token travels in the `XSRF-TOKEN` cookie. `POST /sales` succeeds only when the header or parameter matches.
- **OpenAPI 3 and Swagger UI.** springdoc publishes `/v3/api-docs` and `/swagger-ui.html`; the contract is limited to `/api/v1/**`, both resources require a session, and a dedicated security chain gives Swagger the inline-style CSP it needs without relaxing the strict CSP of the application screens.
- **Reconciliation.** `ApiReconciliationService` computes `sum(movements.quantity)` per lot in one aggregate query and compares it with `lots.quantity`, returning the discrepancies rather than correcting them. The ADMIN-only endpoint is the machine-readable counterpart of the executive report.

### Evidence

`verification/src/test/java/cl/emporio/web/ApiV1ContractTest.java` (9 tests):

- no session returns JSON `401`, never a redirect;
- product pages, product detail with lots, alerts, sale creation and movement history return the expected JSON;
- `POST /sales` validates the body (`400`), enforces the business rules (`422`) and requires CSRF (`403`);
- the CSRF token from `GET /csrf` allows a write when sent as `X-XSRF-TOKEN`;
- `GET /reconciliation` rejects `VENTAS`, allows `ADMIN` and detects a lot without a matching movement;
- `/v3/api-docs` returns an OpenAPI `3.x` document with the expected metadata, and Swagger UI redirects to its index behind a session.

`AutorizacionTest` also enumerates `/api/v1/**` and verifies that VENTAS receives `403` on the ADMIN reconciliation route, while the rest of the API remains authenticated.

### Tradeoffs

The API authenticates with the application session cookie rather than a bearer token, which is the right fit for a LAN application with form login but not for third-party clients across the internet. It covers reads, sale creation and reconciliation; catalog, warehouse and user administration stay on the web. There is no v2 strategy yet: `/api/v1` is versioned in the path, and a breaking change would introduce a second prefix rather than mutate this one.

---

## 10. Challenge 8 — An executive report that reconciles instead of trusting

### What needed to be true

The business needed one page that answers four questions for a date range: how much did we sell, what is the inventory worth, what expires soon, and are the lot quantities still explainable by their movements. The numbers had to be exact in Chilean pesos, the export had to open safely in a spreadsheet, and the reconciliation had to report discrepancies without silently correcting them.

### How it works

- **One read model, four sections.** `ReportesService` is a read-only `@Transactional` service that produces an immutable `ReporteEjecutivo`: sales count and total with the top products (by quantity, ties by revenue), inventory valuation by location (sellable versus physical), expiry windows of 0–7, 8–15 and 16–30 days, and the reconciliation. It reads through the existing repositories and uses `BusinessClock`, so "today" is the business date.
- **Money in cents.** Amounts are computed as `BigDecimal` and exposed as `long` cents (`ingresoTotalCents`, `valorVendibleCents`, …), with a two-decimal peso view for the UI. The CSV includes both, so a spreadsheet can audit the exact integer amounts.
- **Reconciliation as an invariant, reported.** For every lot, the service sums the signed `movements.quantity` — receipts, sales, transfers, adjustments and cancellations — and compares it with `lots.quantity`. It returns the lots checked, the movements checked, the discrepancies and the absolute total difference; it never mutates stock. This is the same invariant the domain tests, `StressConcurrencyTest` and `MariaDbFullFlowIT` assert.
- **Formula-safe CSV.** `/reportes/ejecutivo/csv` emits UTF-8 with a BOM, `;` separators and CRLF endings. `ReportesService.csv` quotes every cell, doubles embedded quotes, and prefixes a cell with an apostrophe when its first non-space character is `=`, `+`, `-` or `@`; tab and carriage return are also in the defensive prefix set. That blocks spreadsheet formula injection without changing the visible text.
- **ADMIN by route.** The screen and the CSV live under `/reportes/**`, which `SecurityConfig` reserves for ADMIN; the controller inherits the rule instead of duplicating it.

### Evidence

`verification/src/test/java/cl/emporio/web/ReportesEjecutivoTest.java` (4 tests):

- ADMIN gets 200 on both the screen and the CSV; VENTAS gets 403 on both.
- A product named `=SUM(A1:A9)`, a location named `+CMD|' /C calc'!A0`, a lot code `-2+3` and a code `@LOTE` all come back with a leading apostrophe, and the helper is checked against all six dangerous prefixes, nulls and embedded quotes.
- A synthetic lot with 5.000 kg and a single 2.000 kg movement appears as a 3.000 kg discrepancy, while the consistent lot is excluded.

### Tradeoffs

The report recomputes from current data on every request; there is no materialised snapshot or cache. For a single shop with bounded history that is the right tradeoff: less state, no invalidation bugs, and the reconciliation always reflects the same rows the application uses. The expiry windows are fixed at 7/15/30 days rather than configurable.

---

## 11. Challenge 9 — Observability and quality gates that fail the build

### What needed to be true

The first release had Actuator on the classpath but no dashboard, no correlated logs and no build gate: SpotBugs was informational, coverage had no threshold, and a regression could reach `main` while every test stayed green. v3.0 had to make the operational state visible and make quality regressions fail the build.

### How it works

- **Optional stack, no default cost.** `docker compose up -d` still starts only the app and MariaDB. `docker compose --profile observability up -d` adds Prometheus (loopback `9090`) and Grafana (loopback `3000`), with bind-mounted provisioning and a versioned dashboard, `emporio-inventario.json`.
- **Metrics that answer business questions.** Micrometer publishes `emporio_ventas_creadas_total`, `emporio_ventas_anuladas_total`, `emporio_lotes_recibidos_total`, `emporio_stock_lotes_aptos` and `emporio_seguridad_bloqueos_login_total`, plus HTTP histograms (`http_server_requests_seconds_*`), JVM/GC/threads, process and HikariCP series. Every series carries `application="emporio"`.
- **Dashboard with three blocks.** The Grafana dashboard groups JVM/process panels (heap, GC p95, threads, uptime), HTTP panels (p50/p95 by route, status classes, 5xx ratio, request rate) and business panels (sales/cancellations per minute, lots received, login lockouts, sellable lots). `allowUiUpdates: false` keeps the JSON in the repository as the source of truth.
- **Scrape without secrets in YAML.** Prometheus reads the ADMIN user and password from files mounted by Compose (`username_file` / `password_file`) and scrapes `/actuator/prometheus` every 15 seconds with 15-day retention. `ActuatorSecurityConfig` keeps `health` public (status only) and requires ADMIN for `info`, `metrics` and `prometheus`.
- **Correlated logs.** `CorrelationIdFilter` accepts or generates a validated `X-Request-Id`, `UsuarioMdcFilter` adds the authenticated user, and `AccessLogFilter` emits one access line per request with method, path, status and duration (successes at `DEBUG`, errors at `INFO`). The id is returned even on 401/403/500.
- **Gates.** SpotBugs runs in `Backend` `verify` with `failOnError=true` and must stay at **0 bugs**; `spotbugs-exclude.xml` documents only the injected `EntityManager`, the Spring-bound form fields and the immutable API DTO lists. JaCoCo `check` enforces **87% lines / 83% instructions**. ArchUnit enforces the layering. The fast suite is the gate that runs on every build.

### Evidence

- `docker/observability/prometheus.yml`, `docker/observability/grafana/provisioning/`, `docker/observability/grafana/dashboards/emporio-inventario.json`.
- `Backend/src/main/java/cl/emporio/config/ActuatorSecurityConfig.java` and `application.properties` (`management.endpoints.web.exposure.include=health,info,metrics,prometheus`, histogram and application tag).
- `Backend/src/main/java/cl/emporio/security/` — correlation, user MDC, access log and the login-lockout counter.
- `docs/OBSERVABILIDAD.md` — stack, endpoints, PromQL examples, dashboard, log correlation and the stack's limits.
- `mvn verify` output: SpotBugs `BugInstance size is 0`; JaCoCo `All coverage checks have been met`; 271 tests, 0 failures.

### Tradeoffs

There is no OpenTelemetry tracing and no Alertmanager: `requestId` correlates logs inside one process, and the dashboard thresholds are recommendations rather than versioned alerts. Prometheus and Grafana bind to loopback by default and have no TLS, which is appropriate for a local/LAN deployment but not for direct internet exposure.

---

## 12. Challenge 10 — Stress: threads, invariants and a benchmark

### What needed to be true

Unit tests with two threads are not enough to trust a pessimistic lock. The system needed scenarios with more contention, mixed operations and an assertion that no sale, receipt, transfer or cancellation could break the stock or the audit trail.

### How it works

`StressConcurrencyTest` (3 tests) uses `Factory` to create all stock through real `receive`/`sell`/`transfer` calls, so the audit invariant applies to every lot. It runs three scenarios:

- **Crossed sales.** Two products with three 10 kg lots each; 14 threads sell `[A, B]` or `[B, A]` (seven each), 1 kg of each product. All 14 sales succeed, 60 kg start − 28 kg sold = 32 kg remaining, 34 movements, and `sum(movements.quantity) == lot.quantity` for all six lots.
- **Concurrent cancellation.** Three 2 kg lots, a 3 kg sale split 2 + 1, then 12 threads cancel the same sale. Exactly one succeeds, eleven fail with "Esta venta ya está anulada", stock returns to 6 kg once, and two `ANULACIÓN` movements total 3 kg.
- **Mixed operations.** 20 kg in each of two locations; 20 threads run six receipts, eight sales and six transfers on the same product. All 20 succeed, final stock is 62 kg (40 + 30 − 8), 14 lots, 28 movements, no negative quantity.

The test prints `STRESS|...` lines with counts and timings, asserts exact counts (not just "no exception"), and repeats the scenarios without changing the expected results.

### Evidence

`docs/CONCURRENCIA-Y-BENCHMARK.md` records a seven-run stability check: 14/14 crossed sales, 1/11 cancellations, 20/20 mixed operations, **0 timeouts and 0 errors in every run**. Wall times ranged from 163–364 ms for crossed sales, 18–74 ms for cancellation and 144–603 ms for mixed operations on the benchmark machine (Windows, Temurin 25, H2 2.3.232 in MariaDB mode). The full fast suite that includes this class reported **160 tests** at the time of the benchmark, **232 tests** in `v3.0.0`, and **276 tests** in the current run (see §18).

### Tradeoffs

The stress suite runs on H2, not MariaDB: it is fast and deterministic, but H2's lock implementation is not MariaDB's. That is why `MariaDbFullFlowIT` repeats the concurrent-sale scenario against a real MariaDB 11.4 container — see §13. The stress test does not impose latency thresholds; a deadlock or lock timeout fails as an unexpected exception, and the timings are printed for observation, not asserted.

---

## 13. Challenge 11 — Proving security and MariaDB behaviour, not just domain rules

### What needed to be true

MockMvc and H2 cannot prove that the servlet container sets `HttpOnly`/`SameSite`, that a session id really changes on login, or that MariaDB's `SELECT ... FOR UPDATE` serialises an inverted-order concurrent sale. The v3.0 verification therefore adds two suites that run where the behaviour actually exists: the security suite runs in the fast build over real HTTP, and the MariaDB suite is tagged and Docker-only.

### The security regression suite

`SecurityHardeningTest` (8 tests) starts the embedded server on a random port and speaks real HTTP with a small `Navegador` client that handles cookies, redirects and CSRF tokens. It covers:

- stored XSS in product name/description and movement reasons, escaped in the detail, catalog and history views;
- mutating POSTs without a CSRF token or with a mismatched one → 403 and no persistence, plus a positive control;
- security headers on login and private pages, and `Cache-Control: no-store` on private responses;
- `JSESSIONID` with `HttpOnly` and `SameSite=Lax`, and the `XSRF-TOKEN` cookie with `SameSite=Lax`;
- session-id rotation on login and rejection of the previous id;
- lockout after repeated failures (a test-local threshold set through properties) even when the correct password is used afterwards;
- VENTAS receiving 403 on ADMIN reads and writes, including `/reportes/inventario.csv` and user creation.

The class is self-contained (`hard.` accounts and a cleanup in `@BeforeEach`) and leaves the existing suites untouched.

### The MariaDB full-flow integration suite

`MariaDbFullFlowIT` (4 tests) starts `mariadb:11.4` with Testcontainers, enables Flyway and `ddl-auto=validate`, and asserts:

- Flyway applied `V1`, `V2` and `V3`, all nine tables use InnoDB, and the eight V2 plus four V3 indexes exist in `information_schema.statistics`;
- multi-lot FEFO order (nearest expiry first, null expiry last), exclusion of held lots, and a full rollback on insufficient stock with no sale, line or movement left behind;
- eight threads selling two products in inverted order; MariaDB serialises the `FOR UPDATE` locks, exactly three sales succeed against 6 kg of the scarce product, five fail with "Stock insuficiente", no deadlock occurs and no quantity goes negative;
- cancellation restores three tranches to their original lots (2/3/1), writes three `ANULACIÓN` movements with actor, reason and sale id, keeps `sum(movements.quantity) == lots.quantity`, and refuses a second cancellation without changing stock or audit.

The `mariadb-it` tag currently runs five tests: this class plus the original `MariaDbSmokeIT`. The suite is excluded from the fast build and runs in its own CI job.

### Why it matters

These suites test the layers where the interesting failures live: the container's cookie flags, the HTTP boundary's CSRF enforcement, and the database's lock behaviour. The security suite stays in the fast build because it only needs the embedded server; the MariaDB suite is slower and needs Docker, so it stays tagged and separate.

---

## 14. Challenge 12 — Security proportionate to a LAN deployment

The threat model is explicit (`docs/SEGURIDAD.md`): known staff on a local network, no direct internet exposure, no MFA or email password recovery. Controls are sized for that context and their limits are written down.

| Concern | Control | Where | Test |
| --- | --- | --- | --- |
| Password storage | BCrypt via `BCryptPasswordEncoder`; 10–72 bytes for users, 12+ characters for the initial admin | `SecurityConfig.passwords`, `InventoryService.createUser`, `config/Bootstrap` | `InventoryTest.passwordChangeChecksCurrentPasswordAndConfirmation` |
| Fail-closed bootstrap | Missing or short `ADMIN_PASSWORD` aborts startup; existing users are never overwritten | `Bootstrap.run` (`users.count() > 0` returns) | — |
| CSRF | `CookieCsrfTokenRepository` with `SameSite=Lax` and a `_csrf` request attribute; every Thymeleaf POST gets the hidden field, and API writes require `X-XSRF-TOKEN` | `SecurityConfig.security` | `SecurityTest.csrfTokenIsExposedToJavascript`, `SecurityHardeningTest`, `ApiV1ContractTest` |
| Duplicate sale submission | Single-use UUID token stored in the session; the POST compares it under `synchronized(session)` and removes it after success | `EmporioController.newSale` / `sell` | `InventoryTest.httpSaleTokenPreventsDuplicateSubmission` |
| Brute force | 5 failures in 15 minutes locks the `(user, IP)` pair for 15 minutes (pre-auth filter + audit); the account locks across IPs only once ≥3 distinct IPs are locked; 10,000-entry cap; scheduled cleanup; Prometheus counter | `security/LoginAttemptService`, `LoginBloqueoFiltro`, `AuditoriaSeguridad` | `SecurityTest.blocksAfterConfiguredFailuresAndShowsClearMessage`, `LoginFlowTest`, `SecurityHardeningTest` |
| Session handling | `changeSessionId()` on login, `HttpOnly` + `SameSite=Lax` session cookie, 30-minute timeout, one session per user | `SecurityConfig`, `application.properties` | `web/SecurityTest.logoutInvalidaLaSesion`, `SecurityHardeningTest` |
| XSS / clickjacking | Strict CSP (`default-src 'self'`, no inline scripts/styles, `frame-ancestors 'self'`), `X-Frame-Options: SAMEORIGIN`, `Referrer-Policy: no-referrer`; Swagger has a separate CSP | `SecurityConfig.CSP`, `CSP_SWAGGER` | `SecurityTest.loginPageSendsHardenedHeaders`, `SecurityHardeningTest` |
| Role drift | Reflection test enumerates every `@RequestMapping` and fails if a route is missing from the declared role table; VENTAS is tested against every ADMIN route, including `/api/v1/reconciliation` | `web/AutorizacionTest` (`todaRutaDeclaraSuRol`, `ventasRecibe403EnRutasAdministrativas`) | same |
| API errors | JSON 401/403 instead of redirects; RFC 7807 bodies with stable error codes | `api/ApiAuthenticationEntryPoint`, `api/ApiAccessDeniedHandler`, `api/ApiExceptionHandler` | `ApiV1ContractTest` |
| Security audit | Structured `AUDIT` logger for LOGIN_OK, LOGIN_FALLIDO, LOGIN_BLOQUEADO, BLOQUEO, LOGOUT, CAMBIO_CLAVE, USUARIO_CREADO, ACCESO_DENEGADO | `security/AuditoriaSeguridad` | `LoginFlowTest.bloqueoQuedaAuditadoParaUsuarioEIp` |
| Error leakage | Friendly 4xx/5xx pages, request id correlation, no SQL or stack traces to the user | `controller/WebAdvice`, `CorrelationIdFilter` | `SecurityTest.notFoundShowsFriendlyPageWithRequestReference` |

Known limits are stated rather than hidden: login counters live in process memory (lost on restart, per-instance), there is no MFA, HSTS is only enabled under the `prod` profile because local WebView2 traffic is plain HTTP, and the API uses the session cookie rather than tokens. `docs/SEGURIDAD.md` §6 lists the twelve things required before exposing the app to the internet. That section is the honest boundary of the security claim.

---

## 15. Challenge 13 — Shipping a Windows WebView2 hybrid

### The constraint

The shop runs Windows. Staff should double-click one icon, not start MariaDB, set environment variables and launch a jar. At the same time, reimplementing the UI as a native application would double the surface area and break the server-rendered model.

### The approach

- **One UI, two entry points.** `Escritorio/Emporio.cs` is a WinForms shell hosting WebView2. It reads `datos/configuracion.json`, validates the port, and navigates to `http://127.0.0.1:{port}/`. The same Thymeleaf application serves the browser and the desktop window.
- **Local runtime.** `Escritorio/Emporio.ps1` initializes the MariaDB data directory on first run, starts `mariadbd` bound to `127.0.0.1`, sets the JDBC environment, starts the bundled `runtime/java/bin/java.exe -jar` process, and opens the local URL. It also implements stop and daily backup using `mariadb-dump --single-transaction --routines --triggers`.
- **Hardened webview.** DevTools, default context menus, status bar, password autosave, autofill, host objects and web messages are disabled; permission requests are denied; navigation is cancelled unless scheme, host and port match the local app (`IsLocalPage`); new windows are handled instead of spawning a browser.
- **Reproducible C# build.** `Escritorio/Compilar.ps1` produces the launchers and app binaries; `docs/ESCRITORIO.md` documents the portable ZIP layout (`Emporio.exe`, `Sistema/EmporioApp.exe`, `Emporio.jar`, `runtime/java`, `runtime/mariadb`).

### Evidence

`Escritorio/Emporio.cs` (`StartAsync`, `IsLocalPage`), `Escritorio/Emporio.ps1` (database bootstrap, process supervision, backup), `Escritorio/Lanzador.cs`, `Escritorio/Compilar.ps1`, and `docs/ESCRITORIO.md`.

### Tradeoffs

The desktop package is Windows x64 only and depends on the WebView2 Runtime. There is no auto-update or code signing. The private delivery package and customer data are not published in the repository; only the source needed to rebuild it is. The web application itself remains runnable on any OS with Java and MariaDB.

---

## 16. What the system does not claim

Good engineering write-ups are as clear about boundaries as about features. Emporio explicitly does **not**:

- issue SII tax documents or operate as a fiscal point of sale;
- integrate scales, barcode scanners or purchase orders;
- support partial returns (cancellation restores the whole sale);
- expose an internet-facing, token-authenticated API: `/api/v1` uses the application session and CSRF, and is intended for the same LAN deployment;
- offer a second API version or a token-based scheme: a breaking change would introduce a new path prefix, not mutate the current one;
- administer the catalog, warehouse or users through the API: those operations remain web-only;
- cover distributed tracing or alerting: Prometheus and Grafana are optional and local, `requestId` correlates logs inside one process, and there are no Alertmanager rules;
- paginate the CSV export or the dashboard aggregates: those still resolve over the full catalog because they need totals, not a page;
- support multiple businesses or branches: locations are warehouse spots inside one business;
- offer MFA, email password recovery or a hardened internet-facing deployment.

The build does claim its gates: SpotBugs must be at zero, JaCoCo must clear 87% lines / 83% instructions, and ArchUnit must pass. The first is enforced by `Backend` `verify`; the other two run in the fast suite. They are build failures, not aspirations in a document.

Validation with the business's own staff, catalog and operating rules is still required before treating the system as the single record of truth. That is a product statement, not a technical disclaimer.

---

## 17. Engineering takeaways

1. **Put the invariant where it can be enforced.** "Stock never negative" is enforced under a database row lock inside one transaction, not in the UI. The product lock, the FEFO query after the lock, and the single transaction boundary make the rule independent of request timing.
2. **A total lock order is cheap insurance.** A `TreeMap` plus ascending id order is a few lines of code and removes the circular-wait class of deadlocks. It also deduplicates repeated products, which makes the lock count predictable.
3. **Rounding is a domain rule, not a formatting detail.** Rounding once per product and giving the residue to the last tranche keeps money exact and the invariant testable.
4. **ORM subtleties deserve a comment and a test.** The `refresh`/`flush` pair in `cancelSale` is not obvious; the cancellation tests make the behaviour regression-proof.
5. **Verify the artifact you ship.** Compiling the real sources from a separate module is more awkward than putting tests next to production code, but it proves the published code, not a copy.
6. **Make the dependency direction executable.** Command records plus four ArchUnit rules turned a documented convention into a build failure. The service no longer imports `Forms`, and a new violation cannot hide in review.
7. **A second entry point is a contract, not a copy.** The API reuses `SellCommand` and `InventoryQueries`; the only new logic is JSON mapping, RFC 7807 errors and CSRF. If the API had reimplemented FEFO, the two would drift.
8. **Reconciliation is a feature, not only a test.** Comparing a lot with the signed sum of its movements turns a domain invariant into an operator-facing report and an ADMIN endpoint. Reporting the discrepancy without auto-correcting it keeps the human in control.
9. **Move work to the database when the data grows.** Pagination, entity graphs and twelve indexes cut the movement screen from 62 SQL statements to 2 and the catalog from 25 to 4; the measurement is in `docs/RENDIMIENTO.md`, not in a hunch.
10. **Observability has to be provisioned, not assumed.** A versioned Grafana dashboard, a scrape config with mounted credentials and `requestId` in every log line are deliverables; Actuator alone is not observability.
11. **Gates beat good intentions.** SpotBugs at zero, a JaCoCo threshold and ArchUnit catch different regressions; all three fail the build before a human reviews the diff.
12. **Test the claim where it lives.** Cookie flags need a real servlet container, CSRF needs the HTTP boundary, and `FOR UPDATE` needs MariaDB. H2 and MockMvc are the fast default, not a substitute for the suites that prove those boundaries.

---

## 18. Where to look

| Path | What it shows |
| --- | --- |
| `Backend/src/main/java/cl/emporio/service/InventoryService.java` | FEFO sale, ordered locking, cancellation, validation, audit |
| `Backend/src/main/java/cl/emporio/service/InventoryQueries.java` | SQL pagination, filters, aggregated stock and the `Pagina<T>` contract |
| `Backend/src/main/java/cl/emporio/service/command/` | Immutable `SellCommand`, `ReceiveLotCommand`, `ProductCommand`, … |
| `Backend/src/main/java/cl/emporio/controller/FormCommands.java` | The only bridge from MVC forms to service commands |
| `Backend/src/main/java/cl/emporio/controller/ReportesController.java` | `/reportes/ejecutivo` screen and CSV download |
| `Backend/src/main/java/cl/emporio/service/ReportesService.java` | Executive report, cents, expiry windows, reconciliation and formula-safe CSV |
| `Backend/src/main/java/cl/emporio/api/` | `/api/v1` controller, DTOs, RFC 7807 handler, reconciliation, OpenAPI config and JSON auth handlers |
| `Backend/src/main/java/cl/emporio/repository/ProductRepository.java` | `lockById` pessimistic lock; paginated catalog query |
| `Backend/src/main/java/cl/emporio/config/SecurityConfig.java` | CSP, CSRF, sessions, roles, API auth chains and Swagger CSP |
| `Backend/src/main/java/cl/emporio/security/LoginAttemptService.java` | Sliding-window lockout with account-wide check |
| `Backend/src/main/java/cl/emporio/controller/EmporioController.java` | MVC routes, single-use sale token, pagination and filters |
| `Backend/src/main/resources/db/migration/` | `V1__inventario.sql`, `V2__indices_y_paginacion.sql`, `V3__constraints_y_indices.sql` |
| `Backend/spotbugs-exclude.xml` | Documented false positives; everything else must stay at zero |
| `verification/pom.xml` | Real-source compilation, H2, Testcontainers, JaCoCo gate, ArchUnit |
| `verification/src/test/java/cl/emporio/` | Domain, pagination, commands, concurrency, security and web tests |
| `verification/src/test/java/cl/emporio/StressConcurrencyTest.java` | 14-thread crossed sales, 12-thread cancellation, 20 mixed operations |
| `verification/src/test/java/cl/emporio/ArchitectureRulesTest.java` | Four ArchUnit dependency rules |
| `verification/src/test/java/cl/emporio/web/ApiV1ContractTest.java` | JSON contract, RFC 7807, CSRF, reconciliation and OpenAPI |
| `verification/src/test/java/cl/emporio/web/SecurityHardeningTest.java` | OWASP regression over the real HTTP server |
| `verification/src/test/java/cl/emporio/web/MariaDbFullFlowIT.java` | Flyway, FEFO, `FOR UPDATE` concurrency and cancellation on MariaDB 11.4 |
| `docker/observability/` | Prometheus config, Grafana provisioning and the versioned dashboard |
| `Escritorio/Emporio.ps1`, `Escritorio/Emporio.cs` | Local runtime supervision and WebView2 shell |
| `docs/ARCHITECTURE.md`, `docs/RENDIMIENTO.md`, `docs/OBSERVABILIDAD.md`, `docs/CONCURRENCIA-Y-BENCHMARK.md`, `docs/SEGURIDAD.md`, `docs/adr/` | Design rationale, measurements, operations, stress evidence, threat model and decision records |
| `docs/RUNBOOK-INCIDENTES.md` | Incident response: verified restore, lock waits, stock reconciliation and credential rotation |

### Reproduce the verification

```bash
./mvnw -B -f Backend/pom.xml clean verify       # compile, package, SpotBugs must be 0
./mvnw -B -f verification/pom.xml clean verify  # 276 tests, coverage gate, ArchUnit
./mvnw -B -f verification/pom.xml test -Dgroups=mariadb-it -DexcludedGroups=   # 5 tests, Docker
```

The fast suite needs only JDK 21. The tagged MariaDB suite starts `mariadb:11.4` and manages its own container; it never touches a real database.

### Verified runs

Executed on 2026-12-01 on `mejoras-2026-11-30`:

| Run | Result |
| --- | --- |
| Fast suite (`verification/pom.xml clean verify`) | **276 tests**, 0 failures/errors, **34 suites**, **105 analyzed classes**, BUILD SUCCESS |
| JaCoCo | **90.87% lines** (1,682/1,851), **88.37% instructions** (11,229/12,707), **68.47% branches** (710/1,037); gate 87%/83% met |
| SpotBugs (`Backend/pom.xml clean verify`) | **0 bugs**, `failOnError=true`, BUILD SUCCESS |
| ArchUnit (`ArchitectureRulesTest`) | **4 rules**, 0 violations |
| MariaDB integration (`-Dgroups=mariadb-it -DexcludedGroups=`) | not run in this verification (requires Docker) |
| Stress suite (`StressConcurrencyTest`) | 14/14 sales, 1/11 cancellations, 20/20 mixed operations; 0 timeouts and 0 errors |

The coverage gate is the current floor: 87% lines and 83% instructions. The measured values are rounded down in `verification/pom.xml`, so a real regression fails the build while a one-line fluctuation does not.

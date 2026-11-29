# Engineering case study: Emporio

**A lot-tracked sales and inventory system for a real food retailer in Ovalle, Chile.**

Emporio is a complete web application for *Emporio Frutos Secos y Quesos / Comercializadora Ángel*, a small retailer selling dried fruit, cheese, seeds and dehydrated goods. It provides lot-level inventory, FEFO consumption, auditable stock movements and a Windows desktop package that runs entirely on the shop's own PC.

This document is written for technical reviewers. Every class, method, test and file path cited here exists in the repository; the design documents and ADRs are linked at the end.

| | |
| --- | --- |
| **Role** | End-to-end delivery — domain modelling, backend, web UI, tests, packaging, deployment |
| **Stack** | Java 21, Spring Boot 3.5.6, Spring MVC + Thymeleaf, Spring Data JPA/Hibernate, Flyway, MariaDB 11.4, Docker Compose, C# WinForms + WebView2 |
| **Scale** | Single business, two roles, eight tables, two Flyway migrations |
| **Verification** | Independent Maven module compiling the real backend sources; H2 fast suite; MariaDB Testcontainers smoke test; JaCoCo; GitHub Actions |
| **Docs** | `README.en.md`, `docs/ARCHITECTURE.md`, `docs/SEGURIDAD.md`, six MADR ADRs |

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
| One business, LAN/local deployment | Form login and server sessions, no multi-tenant model, no public REST API |
| Shop staff, not developers | Server-rendered Thymeleaf pages, Spanish UI, explicit validation messages, one desktop icon |
| Windows PC with no Java/MariaDB installed | Portable desktop package with bundled JRE and MariaDB, managed by `Escritorio/Emporio.ps1` |
| Two roles only | `ADMIN` and `VENTAS`, declared as explicit route rules in `SecurityConfig` |
| Correctness over throughput | Pessimistic per-product locking rather than optimistic retries (`docs/adr/0002-jpa-con-bloqueo-pesimista.md`) |
| Schema must be reproducible | Flyway owns the schema; Hibernate only validates (`ddl-auto=validate`) |
| No test dependencies in the shipped jar | A separate `verification/` Maven module compiles the production sources (`docs/adr/0006-modulo-de-verificacion-independiente.md`) |

The resulting runtime is intentionally small: a browser or the desktop shell talks to Spring MVC, which renders Thymeleaf views; `InventoryService` owns stock writes, `InventoryQueries` owns read models, and JPA talks to MariaDB. There is no SPA and no separate API layer.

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
- **One funnel for all writes.** Receipt, transfer, adjustment, quality change, sale and cancellation all go through `InventoryService.lockProduct` before reading or writing lots. No controller writes stock directly.
- **No circular wait.** A sale locks only products, in ascending id order. A cancellation locks the sale row first and then the products, also in ascending order. The two acquisition graphs cannot form a cycle between them.

### Evidence

`verification/src/test/java/cl/emporio/ConcurrencyTest.java`:

- `bloqueaCadaProductoUnaVezYEnOrdenAscendenteDeId` — a sale listing product 20 before product 5 still calls `lockById(5)` then `lockById(20)`, verified with Mockito `InOrder`, and calls `lockById` exactly twice for three requested lines.
- `dosVentasPorElMismoStockNoDejanCantidadNegativa` — the first sale drains the lot; the second fails with `Stock insuficiente`, and the lot quantity remains zero.

`InventoryTest.simultaneousSalesCannotOversell` is the integration-level check: two threads wait on a `CountDownLatch`, both attempt to sell the last unit, and the test requires exactly one success (`containsExactlyInAnyOrder(true, false)`), one persisted sale, and zero remaining stock.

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

`InventoryTest.cancellationRestoresOriginalLotsExactlyOnce` adds the dashboard check: today's sales total returns to zero after cancellation.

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

It also takes `../Backend/src/main/resources` and `../Frontend` as resources, so Flyway migrations and Thymeleaf templates are the real ones. The module declares its own test dependencies (H2, Spring Boot Test, Security Test, Testcontainers, Awaitility), which never reach the backend jar.

Two execution modes:

- **Fast suite (default)** — `application-test.properties` uses H2 in `MODE=MariaDB` with `ddl-auto=create-drop` and Flyway disabled. No Docker, no external database. Run with `./mvnw -f verification/pom.xml verify`; JaCoCo writes `verification/target/site/jacoco/index.html`.
- **Real MariaDB** — `MariaDbSmokeIT` is tagged `mariadb-it`, excluded from the fast build. It starts a `mariadb:11.4` Testcontainer, injects the JDBC URL with `@DynamicPropertySource`, enables Flyway and sets `ddl-auto=validate`, then verifies a real sale: product, location and a 10 kg lot; a 0.250 kg sale for **$250**; stock at **9.750 kg**; one sale line and one `VENTA` movement, checked with `JdbcTemplate` against the same database. Surefire explicitly includes `**/*IT.java`, and the command re-enables the tag with `-Dgroups=mariadb-it -DexcludedGroups=`.

### Evidence

- `verification/pom.xml` — relative `sourceDirectory`, resource directories, JaCoCo, surefire includes, `groups`/`excludedGroups` properties.
- `verification/src/test/resources/application-test.properties` — H2 profile.
- `verification/src/test/java/cl/emporio/web/MariaDbSmokeIT.java` — Testcontainers + Flyway assertions.
- `.github/workflows/ci.yml` — four jobs: build/verify (Java 21, plus Java 25 on pushes), coverage publication, a MariaDB integration job that runs `docker info` and the tagged suite, and a Docker image build that runs on pushes to `main`.

### Tradeoffs

The module duplicates dependency declarations and uses repository-relative paths, so versions must be kept in sync with `Backend/pom.xml`. That cost is documented in ADR 0006 and is accepted in exchange for testing the exact sources that ship.

---

## 7. Challenge 5 — Security proportionate to a LAN deployment

The threat model is explicit (`docs/SEGURIDAD.md`): known staff on a local network, no direct internet exposure, no MFA or email password recovery. Controls are sized for that context and their limits are written down.

| Concern | Control | Where | Test |
| --- | --- | --- | --- |
| Password storage | BCrypt via `BCryptPasswordEncoder`; 10–72 bytes for users, 12+ characters for the initial admin | `SecurityConfig.passwords`, `InventoryService.createUser`, `config/Bootstrap` | `InventoryTest.passwordChangeChecksCurrentPasswordAndConfirmation` |
| Fail-closed bootstrap | Missing or short `ADMIN_PASSWORD` aborts startup; existing users are never overwritten | `Bootstrap.run` (`users.count() > 0` returns) | — |
| CSRF | `CookieCsrfTokenRepository` with `SameSite=Lax` and a `_csrf` request attribute; every Thymeleaf POST gets the hidden field | `SecurityConfig.security` | `SecurityTest.csrfTokenIsExposedToJavascript`, `web/SecurityTest.csrfObligatorio` |
| Duplicate sale submission | Single-use UUID token stored in the session; the POST compares it under `synchronized(session)` and removes it after success | `EmporioController.newSale` / `sell` | `InventoryTest.httpSaleTokenPreventsDuplicateSubmission` |
| Brute force | 5 failures in 15 minutes locks the account for 15 minutes, across IPs; 10,000-entry cap; scheduled cleanup | `security/LoginAttemptService` | `SecurityTest.blocksAfterConfiguredFailuresAndShowsClearMessage` |
| Session handling | `changeSessionId()` on login, `HttpOnly` + `SameSite=Lax` session cookie, 30-minute timeout, one session per user | `SecurityConfig`, `application.properties` | `web/SecurityTest.logoutInvalidaLaSesion` |
| XSS / clickjacking | Strict CSP (`default-src 'self'`, no inline scripts/styles, `frame-ancestors 'self'`), `X-Frame-Options: SAMEORIGIN`, `Referrer-Policy: no-referrer` | `SecurityConfig.CSP` | `SecurityTest.loginPageSendsHardenedHeaders`, `web/SecurityTest.cabecerasDeSeguridad` |
| Role drift | Reflection test enumerates every `@RequestMapping` and fails if a route is missing from the declared role table; VENTAS is tested against every ADMIN route | `web/AutorizacionTest` (`todaRutaDeclaraSuRol`, `ventasRecibe403EnRutasAdministrativas`) | same |
| Security audit | Structured `AUDIT` logger for LOGIN_OK, LOGIN_FALLIDO, LOGIN_BLOQUEADO, BLOQUEO, LOGOUT, CAMBIO_CLAVE, USUARIO_CREADO, ACCESO_DENEGADO | `security/AuditoriaSeguridad` | — |
| Error leakage | Friendly 4xx/5xx pages, request id correlation, no SQL or stack traces to the user | `controller/WebAdvice`, `CorrelationIdFilter` | `SecurityTest.notFoundShowsFriendlyPageWithRequestReference` |

Known limits are stated rather than hidden: login counters live in process memory (lost on restart, per-instance), there is no MFA, and HSTS is only enabled under the `prod` profile because local WebView2 traffic is plain HTTP. `docs/SEGURIDAD.md` §6 lists the twelve things required before exposing the app to the internet. That section is the honest boundary of the security claim.

---

## 8. Challenge 6 — Shipping a Windows WebView2 hybrid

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

## 9. What the system does not claim

Good engineering write-ups are as clear about boundaries as about features. Emporio explicitly does **not**:

- issue SII tax documents or operate as a fiscal point of sale;
- integrate scales, barcode scanners or purchase orders;
- support partial returns (cancellation restores the whole sale);
- provide a metrics dashboard or an observability stack — there are business counters exposed through Actuator/Prometheus, but no dashboard or alert routing;
- paginate every list: catalog, movements and warehouse use SQL pagination (`InventoryQueries`), while the sales screen defaults to the latest 100 (`findTop100ByOrderByIdDesc`) and product history is capped at 100;
- enforce a coverage threshold; JaCoCo reports coverage but the build does not fail on it;
- support multiple businesses or branches: locations are warehouse spots inside one business;
- offer MFA, email password recovery or a hardened internet-facing deployment.

Validation with the business's own staff, catalog and operating rules is still required before treating the system as the single record of truth. That is a product statement, not a technical disclaimer.

---

## 10. Engineering takeaways

1. **Put the invariant where it can be enforced.** "Stock never negative" is enforced under a database row lock inside one transaction, not in the UI. The product lock, the FEFO query after the lock, and the single transaction boundary make the rule independent of request timing.
2. **A total lock order is cheap insurance.** A `TreeMap` plus ascending id order is a few lines of code and removes the circular-wait class of deadlocks. It also deduplicates repeated products, which makes the lock count predictable.
3. **Rounding is a domain rule, not a formatting detail.** Rounding once per product and giving the residue to the last tranche keeps money exact and the invariant testable.
4. **ORM subtleties deserve a comment and a test.** The `refresh`/`flush` pair in `cancelSale` is not obvious; the three cancellation tests make the behaviour regression-proof.
5. **Verify the artifact you ship.** Compiling the real sources from a separate module is more awkward than putting tests next to production code, but it proves the published code, not a copy.
6. **Match security to deployment, then state the gap.** A LAN app with form login, CSRF, lockout and a strict CSP is defensible; pretending it is internet-ready would not be. The "what is missing" list is part of the deliverable.
7. **Packaging is product work.** The Windows shell, bundled runtime, startup script and backups are why the system is usable by non-technical staff, not an afterthought.

---

## 11. Where to look

| Path | What it shows |
| --- | --- |
| `Backend/src/main/java/cl/emporio/service/InventoryService.java` | FEFO sale, ordered locking, cancellation, validation, audit |
| `Backend/src/main/java/cl/emporio/repository/ProductRepository.java` | `lockById` pessimistic lock; paginated catalog query |
| `Backend/src/main/java/cl/emporio/config/SecurityConfig.java` | CSP, CSRF, sessions, roles, login handlers |
| `Backend/src/main/java/cl/emporio/security/LoginAttemptService.java` | Sliding-window lockout with account-wide check |
| `Backend/src/main/java/cl/emporio/controller/EmporioController.java` | MVC routes, single-use sale token |
| `Backend/src/main/resources/db/migration/` | `V1__inventario.sql`, `V2__indices_y_paginacion.sql`, `V3__constraints_y_indices.sql` |
| `verification/pom.xml` | Real-source compilation, H2, Testcontainers, JaCoCo |
| `verification/src/test/java/cl/emporio/` | Domain, concurrency, cancellation, security and web tests |
| `Escritorio/Emporio.ps1`, `Escritorio/Emporio.cs` | Local runtime supervision and WebView2 shell |
| `docs/ARCHITECTURE.md`, `docs/SEGURIDAD.md`, `docs/adr/` | Design rationale, threat model, decision records |

### Reproduce the verification

```bash
./mvnw -f Backend/pom.xml clean package
./mvnw -f verification/pom.xml clean verify      # H2 fast suite + JaCoCo
./mvnw -f verification/pom.xml verify -Dgroups=mariadb-it -DexcludedGroups=   # needs Docker
```

The fast suite needs only JDK 21. The MariaDB integration test pulls `mariadb:11.4` and manages its own container; it never touches a real database.

### Verified run

Executed on 2026-11-29 against this checkout:

```text
./mvnw -B -ntp -f verification/pom.xml clean verify
[INFO] Tests run: 157, Failures: 0, Errors: 0, Skipped: 0
[INFO] Analyzed bundle 'Verificación independiente del código final' with 50 classes
[INFO] BUILD SUCCESS
```

JaCoCo reported **87.5% line coverage** (948 of 1,084 lines) and **62.3% branch coverage** (403 of 647 branches) across the 50 production classes compiled from `Backend/src/main/java`. The HTML report is written to `verification/target/site/jacoco/index.html`. Coverage is reported, not enforced: there is no build-blocking threshold.

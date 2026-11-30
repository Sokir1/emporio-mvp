# Arquitectura de Emporio

Emporio es un sistema de ventas, inventario y bodega para el Emporio Frutos Secos y Quesos / Comercializadora Ángel, en Ovalle. Este documento describe los actores, los contenedores, el modelo de datos, los flujos críticos y las reglas de dependencia del código. Se escribió contrastando `Backend/src/main/java`, las migraciones `V1__inventario.sql`, `V2__indices_y_paginacion.sql` y `V3__constraints_y_indices.sql`, las plantillas de `Frontend` y el stack de `docker/observability`; las decisiones se registran en [`docs/adr/`](adr/) y el diccionario de columnas en [`docs/MODELO-DE-DATOS.md`](MODELO-DE-DATOS.md).

## 1. Contexto y actores

El sistema atiende un negocio con dos perfiles. La administración mantiene el catálogo y la bodega; ventas consulta existencias y registra ventas. No hay integración con sistemas externos de terceros: la única dependencia de datos es MariaDB, y la API, los reportes CSV y las métricas se generan desde la propia aplicación. Un cliente HTTP puede operar sobre `/api/v1` con los mismos roles y la misma sesión que la web.

```mermaid
flowchart LR
    Admin([Administración]) --> Emporio[Sistema Emporio]
    Ventas([Ventas]) --> Emporio
    Api([Cliente de la API REST]) --> Emporio
    Emporio --> DB[(MariaDB)]
    Emporio --> CSV[Reporte ejecutivo CSV]
    Emporio --> Swagger[OpenAPI / Swagger UI]
    Prometheus[Prometheus] -.->|scrape ADMIN| Emporio
```

| Actor | Rol | Qué puede hacer |
| --- | --- | --- |
| Administración | `ADMIN` | Catálogo, entradas, traslados, ajustes, calidad, ubicaciones, proveedores, usuarios y anulación de ventas. También vende, consulta, descarga reportes y concilia stock |
| Ventas | `VENTAS` | Consultar resumen, productos, bodega, alertas e historial; registrar ventas; cambiar su propia contraseña |
| Integración | `ADMIN` / `VENTAS` con sesión | Consultar catálogo, alertas, ventas y movimientos por `/api/v1`, registrar ventas y leer el contrato OpenAPI; la conciliación queda en `ADMIN` |

El primer administrador se crea al arrancar (`Bootstrap`) solo si la tabla `app_users` está vacía y existe `ADMIN_PASSWORD`. El resto de las cuentas las crea la administración desde `/usuarios`. El reloj de negocio (`BusinessClock`) fija la zona `America/Santiago`, de modo que “hoy” y la fecha de las ventas no dependen de la zona del servidor.

## 2. Contenedores

```mermaid
flowchart LR
    Browser[Navegador] --> Security[Spring Security]
    Desktop[Emporio.exe<br/>WebView2] --> Security
    HttpClient[Cliente HTTP] --> Security
    Security --> MVC[EmporioController]
    Security --> Api[ApiInventoryController]
    Security --> Reports[ReportesController]
    Security --> Actuator[Actuator]
    MVC --> Views[18 plantillas Thymeleaf]
    MVC --> Service[InventoryService]
    MVC --> Queries[InventoryQueries]
    Api --> Service
    Api --> Queries
    Reports --> Service
    Api -.->|lecturas directas| Repos[Repositorios JPA]
    MVC -.->|lecturas directas| Repos
    Service --> Repos
    Queries --> Repos
    Repos -->|Hibernate valida| DB[(MariaDB 11.x)]
    Flyway[Flyway] -->|V1 + V2 + V3| DB
    Prometheus[Prometheus<br/>perfil observability] -.->|/actuator/prometheus| Actuator
```

| Contenedor | Tecnología | Responsabilidad |
| --- | --- | --- |
| Web | Spring MVC + Thymeleaf | Renderiza el HTML en el servidor; cada formulario es un `POST` con CSRF; el éxito redirige y los errores de validación vuelven a la vista |
| API REST | Spring MVC en `cl.emporio.api` | Fachada JSON de `/api/v1` con DTOs, paginación, errores RFC 7807 y contrato OpenAPI |
| Reportes | `ReportesController` + `ReportesService` | Reporte ejecutivo HTML y CSV, valorización y conciliación, solo `ADMIN` |
| Observabilidad | Actuator + Micrometer + Prometheus/Grafana | Health, métricas HTTP/JVM/negocio, dashboard versionado y logs con `requestId` |
| Escritorio | C# WinForms + WebView2 | Abre la misma web en una ventana, inicia el backend local y ofrece respaldo y apagado |
| Servicios | Spring `@Service` | `InventoryService` concentra las escrituras de stock; `InventoryQueries` arma las vistas de lectura y `ReportesService` los informes |
| Persistencia | Spring Data JPA + Hibernate | Repositorios, entidades y bloqueo pesimista; `open-in-view=false` |
| Base de datos | MariaDB | Estado durable; el esquema lo crea y versiona Flyway |
| Migraciones | Flyway | Aplica `V1__inventario.sql`, `V2__indices_y_paginacion.sql` y `V3__constraints_y_indices.sql` al arrancar; Hibernate solo valida |

No hay una SPA: la web es server-side y la API es una segunda fachada, no una lógica paralela. Ambas capas de entrada dependen de los mismos servicios. El escritorio no reimplementa pantallas: el paquete Windows incluye Java y MariaDB locales y el lanzador `Escritorio/Emporio.ps1` arranca el backend en `127.0.0.1`. El módulo `verification` es infraestructura de pruebas y Docker Compose (con el perfil `observability`) es una vía de despliegue local; ninguno forma parte del runtime web.

## 3. Modelo de datos

El esquema tiene ocho tablas y ninguna relación muchos-a-muchos. Las entidades JPA usan asociaciones `@ManyToOne` unidireccionales, sin colecciones, para evitar cargas perezosas fuera de la transacción.

```mermaid
erDiagram
    APP_USERS {
        bigint id PK
        varchar username UK
        varchar role
        boolean enabled
    }
    PRODUCTS {
        bigint id PK
        varchar sku UK
        varchar name
        varchar unit
        decimal sale_price
        boolean active
    }
    LOCATIONS {
        bigint id PK
        varchar name UK
    }
    SUPPLIERS {
        bigint id PK
        varchar name
    }
    LOTS {
        bigint id PK
        bigint product_id FK
        bigint location_id FK
        bigint supplier_id FK
        decimal quantity
        date expires_on
        varchar quality
    }
    SALES {
        bigint id PK
        datetime created_at
        varchar actor
        decimal total
        boolean cancelled
    }
    SALE_LINES {
        bigint id PK
        bigint sale_id FK
        bigint lot_id FK
        decimal quantity
        decimal subtotal
    }
    MOVEMENTS {
        bigint id PK
        bigint lot_id FK
        bigint sale_id FK
        datetime created_at
        varchar kind
        decimal quantity
    }

    PRODUCTS ||--o{ LOTS : "tiene"
    LOCATIONS ||--o{ LOTS : "almacena"
    SUPPLIERS |o--o{ LOTS : "provee"
    SALES ||--|{ SALE_LINES : "compone"
    LOTS ||--o{ SALE_LINES : "se vende en"
    LOTS ||--o{ MOVEMENTS : "audita"
    SALES |o--o{ MOVEMENTS : "origina"
```

- `Product` define el SKU, la categoría, la unidad (`kg` o `unidad`), el stock mínimo y el precio de venta en CLP entero. `active` archiva el producto; no se puede archivar con existencias positivas.
- `Lot` es la unidad real de stock: producto, ubicación, proveedor opcional, código de lote, cantidad, costo, recepción, vencimiento opcional y calidad (`APTO` o `RETENIDO`). Los traslados crean otro registro de lote con el mismo `code`, porque la ubicación forma parte de la identidad física.
- `Sale` y `SaleLine` guardan la venta y sus tramos. Cada línea apunta al lote consumido y conserva `unit_price` y `subtotal` como foto histórica: cambiar el precio del producto no altera ventas pasadas.
- `Movement` es el registro de auditoría de stock; `Location`, `Supplier` y `AppUser` completan catálogo, procedencia y acceso. `Sales.total` debe ser la suma de `SaleLine.subtotal`, y `Movement.quantity` puede ser negativa, cero o positiva según el tipo. Ambas reglas se aplican en el servicio, no con `CHECK` en la base.

Los tipos exactos, nulabilidad, índices y restricciones están en el [diccionario de datos](MODELO-DE-DATOS.md). La migración crea índices para FEFO (`product_id, location_id, expires_on`), vencimientos y fechas de venta/movimiento.

## 4. Flujos
### 4.1 Venta con FEFO, bloqueo y reparto entre lotes

```mermaid
sequenceDiagram
    actor V as Ventas
    participant C as EmporioController
    participant S as InventoryService
    participant P as ProductRepository
    participant L as LotRepository
    participant R as Repositorios de venta
    V->>C: POST /ventas/nueva
    C->>C: valida token de sesión y listas
    C->>S: sell(ubicación, ítems, pago, actor)
    S->>S: agrupa por producto y ordena ids
    loop productos en orden ascendente de id
        S->>P: lockById(id), SELECT ... FOR UPDATE
    end
    S->>R: guarda Sale con total 0
    loop cada producto
        S->>L: findByProductIdOrderByIdAsc
        S->>S: filtra y ordena por FEFO
        alt stock vendible menor que la cantidad
            S-->>C: BusinessException
            C-->>V: 422 y rollback total
        else stock suficiente
            loop lotes hasta cubrir la cantidad
                S->>R: guarda SaleLine, descuenta lote y audita VENTA
            end
            S->>S: acumula el total del producto
        end
    end
    S->>R: actualiza Sale.total
    C-->>V: 302 a /ventas/:id
```

Antes de tocar stock, el controlador valida el token de formulario de la sesión; el servicio valida el medio de pago, que haya entre 1 y 50 líneas, que las cantidades sean positivas y que la ubicación exista. Los productos repetidos se agrupan en un `TreeMap`, de modo que se bloquean una sola vez y en orden de id. Si falta stock de cualquier producto, la excepción revierte la venta, las líneas, los movimientos y todos los descuentos anteriores.
El formulario de venta pide `GET /ventas/nueva?locationId=…` cuando hay un lugar elegido: `EmporioController` delega en `InventoryQueries.vendiblesEn`, que reutiliza la consulta agregada `LotRepository.resumenPorProductos` con el filtro de ubicación (la misma regla de disponibilidad de `InventoryService.available`) y descarta los productos sin stock vendible allí. Sin el parámetro se conserva el listado histórico con la suma de todas las ubicaciones; con JavaScript el cambio de lugar reenvía el formulario como GET y sin JavaScript el botón «Ver disponibilidad» hace lo mismo.
El total se calcula una vez por producto: `cantidad × precio`, redondeado a peso con `HALF_UP`. Al repartir entre lotes, cada tramo usa `DOWN` y el último recibe el residuo, para que la suma de subtotales sea exactamente el total. Una venta con una sola línea por lote no pierde pesos por redondeo.

### 4.2 Recepción de un lote

```mermaid
sequenceDiagram
    actor A as Administración
    participant C as EmporioController
    participant S as InventoryService
    participant P as ProductRepository
    participant L as LotRepository
    participant M as MovementRepository
    A->>C: POST /entradas/nueva
    C->>S: receive(form, actor)
    S->>P: lockById(productId)
    S->>S: valida producto activo, fechas, calidad y cantidad
    S->>L: guarda Lot
    S->>M: guarda Movement ENTRADA positivo
    C-->>A: 302 a /bodega
```

La recepción no puede tener fecha futura; el vencimiento no puede ser anterior a la recepción ni anterior a hoy; la calidad solo admite `APTO` o `RETENIDO`; el motivo es obligatorio. Aunque solo agrega stock, también bloquea el producto para serializarse con ventas, traslados y archivado. El lote y su movimiento se confirman en la misma transacción.

### 4.3 Anulación de una venta

```mermaid
sequenceDiagram
    actor A as Administración
    participant C as EmporioController
    participant S as InventoryService
    participant SR as SaleRepository
    participant L as LotRepository
    participant P as ProductRepository
    participant M as MovementRepository
    A->>C: POST /ventas/:id/anular
    C->>S: cancelSale(id, motivo, actor)
    S->>SR: lockById(id)
    S->>S: rechaza si ya está anulada o falta el motivo
    S->>L: findBySaleIdOrderByIdAsc
    S->>P: bloquea los productos en orden de id
    loop cada SaleLine
        S->>L: em.refresh(lote)
        S->>L: quantity += cantidad de la línea
        S->>M: guarda Movement ANULACIÓN positivo
        S->>L: em.flush()
    end
    S->>S: cancelled = true y cancellationReason
    C-->>A: 302 a /ventas/:id
```

La anulación es total, no parcial. Bloquea primero la venta para que dos anulaciones simultáneas no repongan dos veces, y después los productos en orden de id. El `refresh` y el `flush` son necesarios porque varias líneas pueden apuntar al mismo lote: sin ellos, la segunda línea descartaría el aumento pendiente de la primera.

### 4.4 Login con Spring Security

```mermaid
sequenceDiagram
    actor U as Usuario
    participant F as Filtro Spring Security
    participant UDS as UserDetailsService
    participant UR as UserRepository
    U->>F: POST /login con CSRF
    F->>UDS: loadUserByUsername
    UDS->>UR: findByUsernameIgnoreCase
    UR-->>UDS: AppUser desde MariaDB
    UDS-->>F: User con ROLE_ADMIN o ROLE_VENTAS
    F->>F: BCryptPasswordEncoder.matches
    alt credenciales válidas
        F-->>U: sesión nueva y 302 a /
    else inválidas
        F-->>U: 302 a /login?error
    end
```

La autenticación es por formulario y sesión del servidor, no por JWT. `SecurityConfig` define `BCryptPasswordEncoder`, el `UserDetailsService` que lee `app_users`, la página de login y el logout. El usuario deshabilitado (`enabled = false`) no puede entrar. El cambio de contraseña desde `/mi-cuenta` invalida la sesión y obliga a un login nuevo. La CSP permite scripts, estilos e imágenes del propio origen y prohíbe el embebido en frames.

### 4.5 API REST versionada

```mermaid
sequenceDiagram
    actor C as Cliente HTTP
    participant S as Spring Security
    participant A as ApiInventoryController
    participant Q as InventoryQueries
    participant V as InventoryService
    C->>S: GET /api/v1/products con sesión
    S->>A: petición autorizada
    A->>Q: productos(page, size, filtros)
    Q-->>A: página, totales y stock calculado
    A-->>C: 200 application/json
    C->>S: POST /api/v1/sales con X-XSRF-TOKEN
    S->>A: sesión y CSRF válidos
    A->>V: sell(SellCommand)
    V-->>A: Sale persistida
    A-->>C: 201 con el resumen de la venta
```

La API no reimplementa las reglas: convierte el JSON a `SaleLineInput`/`SellCommand` y delega en `InventoryService`, y lee con `InventoryQueries`. `GET /api/v1/products` acepta el parámetro opcional `locationId`: los totales de cada fila se calculan solo con esa ubicación y la forma del contrato no cambia cuando el parámetro está ausente. `ApiExceptionHandler` traduce los errores de dominio a RFC 7807 (`application/problem+json`) con 400 de validación, 404, 409, 422 y 403; un cliente sin sesión recibe 401 JSON en lugar de una redirección al login (`ApiAuthenticationEntryPoint`). El contrato se publica con springdoc en `/v3/api-docs` y Swagger UI en `/swagger-ui.html`, ambas con sesión y CSP propia para los estilos de Swagger.

### 4.6 Reporte ejecutivo y observabilidad

`ReportesController` expone `GET /reportes/ejecutivo` y `GET /reportes/ejecutivo/csv`, solo para `ADMIN`. `ReportesService` lee ventas, líneas, lotes y movimientos y devuelve records inmutables (sin entidades JPA perezosas): resumen de ventas e ingreso del período —30 días por defecto—, ranking de productos, valorización por ubicación separando stock vendible de físico, vencimientos en ventanas de 0–7/8–15/16–30 días y conciliación lote vs movimientos. La exportación usa `;`, CRLF y neutraliza celdas que empiezan con `=`, `+`, `-` o `@` para que una planilla no las ejecute como fórmula.

Actuator publica `health`, `info`, `metrics` y `prometheus` bajo `/actuator`. `health` (y sus probes) es público y sin detalles; el resto exige `ADMIN` por HTTP Basic en una cadena aparte (`ActuatorSecurityConfig`). Micrometer exporta métricas HTTP (con histograma para p95), JVM y de negocio; Prometheus hace scrape cada 15 s con credenciales montadas por Docker Compose y Grafana consume el dashboard `emporio-inventario` versionado en `docker/observability`. Los logs incluyen `requestId` y usuario en el MDC. El detalle está en [`OBSERVABILIDAD.md`](OBSERVABILIDAD.md).

## 5. Capas y reglas de dependencia

| Capa | Responsabilidad | Regla |
| --- | --- | --- |
| `controller` | Rutas MVC, binding de formularios, mensajes flash, códigos HTTP | No implementa reglas de stock; delega escrituras en el servicio |
| `api` | Rutas `/api/v1`, DTOs JSON, RFC 7807 y OpenAPI | Fachada del servicio: no escribe stock ni depende de los formularios MVC |
| `service` | Validaciones de dominio, transacciones, bloqueos, auditoría y consultas de lectura | `InventoryService` es el único punto de escritura de stock |
| `repository` | Consultas Spring Data y bloqueo pesimista | Sin lógica de negocio |
| `model` | Entidades JPA y `Lot.isExpired(LocalDate)` | Sin dependencias de Spring MVC; recibe la fecha del `BusinessClock` |

`InventoryService` está anotado `@Transactional`: cada operación pública abre una transacción y cualquier `BusinessException` la revierte. Concentra las escrituras porque una venta debe validar, bloquear, descontar y auditar de forma atómica. Si un controlador guardara un `Lot` directamente, se saltaría el bloqueo del producto y no dejaría `Movement`; por eso `InventoryQueries` es de solo lectura y ningún otro servicio escribe stock.

`InventoryService` recibe comandos inmutables del paquete `cl.emporio.service.command` (`ProductCommand`, `ReceiveLotCommand`, `SellCommand`, `TransferCommand`, `AdjustStockCommand`, `QualityChangeCommand`, `CancelSaleCommand`, `UserCommand`, etc.). `EmporioController` conserva los `Forms` con sus anotaciones de Bean Validation y los traduce con `FormCommands` antes de llamar al servicio; así la dependencia va siempre de controller a service y el servicio puede reutilizarse fuera de la web. `Bootstrap` también usa un `UserCommand` directo.

Los vencimientos no leen el reloj del sistema. `Lot.isExpired(LocalDate today)` recibe la fecha de `BusinessClock`, que es la única fuente de "hoy" y "ahora" para stock, alertas y auditoría. Un lote que vence hoy sigue siendo vendible (la comparación es estrictamente anterior); las plantillas reciben `today` como atributo de modelo y llaman al método con esa fecha.

Hay una desviación consciente de la separación estricta: `EmporioController` inyecta repositorios para lecturas de detalle y catálogos, en lugar de pasar todo por un servicio. Es una simplificación aceptable mientras las lecturas sean simples. Las reglas de dependencia se verifican con ArchUnit en `ArchitectureRulesTest`: `service`, `model` y `repository` no dependen de `controller`, `web` ni `api`; `model` tampoco de `service` ni `repository`; y `api` no depende de `controller` ni `web`. El test se ejecuta sobre todo `cl.emporio`, por lo que una nueva clase de `ReportesService`, `ReportesController` o del paquete `api` entra en las reglas sin configuración extra.

`WebAdvice` traduce `BusinessException` a `422` con la plantilla `error`, `DataIntegrityViolationException` a `409` y los recursos inexistentes a `404` mediante `ResponseStatusException`. `open-in-view=false` obliga a resolver las asociaciones dentro de la transacción y evita consultas implícitas al renderizar.

## 6. Concurrencia

Las ventas concurrentes son el riesgo principal: dos cajas o dos pestañas podrían vender la misma última unidad. El sistema la resuelve en la base de datos, no con memoria del proceso.

- `ProductRepository.lockById` usa `@Lock(PESSIMISTIC_WRITE)`; Hibernate emite `SELECT ... FOR UPDATE` y MariaDB bloquea la fila del producto hasta el commit o rollback.
- Toda operación que modifica stock llama a `lockProduct`: recepción, traslado, ajuste, cambio de calidad, venta y anulación. El bloqueo es por producto, no por lote.
- En una venta, los ids se acumulan en un `TreeMap` y se bloquean en orden ascendente. La anulación hace lo mismo con los productos de sus líneas. Un orden total de adquisición impide la espera circular que produce un deadlock cuando dos transacciones necesitan los mismos dos productos en distinto orden.
- La transacción usa `READ_COMMITTED`. La segunda venta espera el bloqueo, y cuando lo obtiene consulta los lotes ya confirmados por la primera; no reutiliza una lectura anterior porque la consulta de lotes ocurre después del bloqueo.
- Si el stock no alcanza, el servicio lanza `BusinessException` y la transacción se revierte completa: no queda venta, línea, movimiento ni descuento parcial.

Con dos ventas simultáneas del último lote, una obtiene el bloqueo, vende y confirma; la otra queda esperando, lee el stock en cero y termina con `422`. La prueba `simultaneousSalesCannotOversell` de `verification` ejecuta ese escenario y exige exactamente una venta exitosa y ninguna cantidad negativa.

El bloqueo por producto es conservador: dos ventas del mismo producto en ubicaciones distintas se serializan aunque no compitan por los mismos lotes. Es el precio de una regla fácil de razonar. No hay `@Version`, no hay reintentos automáticos ni timeout de bloqueo configurado; una transacción larga puede hacer esperar a las demás. La anulación bloquea primero la venta y luego los productos, mientras que la venta solo bloquea productos, así que no se forma un ciclo entre ambas.

## 7. Auditoría

Cada cambio de stock crea una fila en `movements` dentro de la misma transacción. Si la operación falla, el movimiento también desaparece: no hay auditoría de intentos fallidos, solo de cambios confirmados.

| `kind` | Origen | Signo de `quantity` | `sale_id` |
| --- | --- | --- | --- |
| `ENTRADA` | Recepción de lote | Positivo | Nulo |
| `TRASLADO SALIDA` | Origen del traslado | Negativo | Nulo |
| `TRASLADO ENTRADA` | Lote destino del traslado | Positivo | Nulo |
| `AJUSTE` | Conteo o merma | Delta, positivo o negativo | Nulo |
| `CALIDAD` | Paso a `APTO` o `RETENIDO` | Cero; el estado va en el motivo | Nulo |
| `VENTA` | Descuento por tramo de lote | Negativo | Venta que lo originó |
| `ANULACIÓN` | Reposición de una línea | Positivo | Venta anulada |

Todos los movimientos llevan `actor` (nombre de usuario), `reason`, `created_at` y `lot_id`. El motivo es obligatorio en recepción, traslado, ajuste, calidad y anulación; en la venta se genera como `Venta #id`. La suma de `quantity` de todos los movimientos de un lote debería coincidir con su cantidad actual, porque cada alta, ajuste, venta, traslado y anulación pasa por `audit`. Es una invariante de aplicación, no una restricción de base.

El historial es de solo lectura: no hay endpoints para editar o borrar movimientos. Esto permite explicar por qué un lote tiene la cantidad que tiene y quién hizo el cambio. Lo que no registra es el estado anterior y posterior de la fila, la IP o sesión, los cambios de precio, las altas de usuarios ni los intentos de login; para eso haría falta otra tabla de auditoría.

## 8. Seguridad y autorización

La autenticación es por formulario con contraseña BCrypt (10 a 72 bytes; 12 como mínimo para el administrador inicial), sesión de 30 minutos, cookie `HttpOnly` y `SameSite=Lax`. CSRF está activo por defecto en Spring Security y lo usan todos los formularios; la venta agrega además un token de un solo uso en la sesión para evitar el doble envío. La CSP permite scripts, estilos e imágenes del propio origen y prohíbe el embebido en frames.

- **Público:** `/login`, `/assets/**`, `/error`, `/favicon.ico`; en actuator, `health` y sus probes (solo `status`, sin detalles).
- **Autenticado:** `/`, `/productos`, `/bodega`, `/alertas`, `/movimientos`, `/ventas`, `/mi-cuenta/clave`, `/api/v1/**` (salvo conciliación), la documentación `/v3/api-docs` y `/swagger-ui/**`.
- **Solo `ADMIN`:** alta, edición y archivado de productos, `/entradas/**`, `/bodega/trasladar`, `/bodega/ajustar`, `/bodega/calidad`, `/ubicaciones/**`, `/proveedores/**`, `/usuarios/**`, `/ventas/*/anular`, `/reportes/**` (inventario, ejecutivo y CSV), `/api/v1/reconciliation` y `info`/`metrics`/`prometheus` de actuator por HTTP Basic.

Por defecto el servidor escucha en `127.0.0.1:8080`; no publica TLS. Para producción se espera un proxy inverso que termine HTTPS (ver [despliegue](DESPLIEGUE.md)). Hay bloqueo temporal por intentos fallidos (5 en 15 minutos, configurable) y auditoría de seguridad en el logger `AUDIT`; no hay MFA ni recuperación de contraseña por correo: la administración crea usuarios y cada persona cambia su clave desde “Mi cuenta”. El detalle está en [SEGURIDAD.md](SEGURIDAD.md).

## 9. Decisiones

| ADR | Decisión |
| --- | --- |
| [0001](adr/0001-spring-boot-con-thymeleaf.md) | Spring Boot con Thymeleaf y renderizado en servidor |
| [0002](adr/0002-jpa-con-bloqueo-pesimista.md) | JPA con bloqueo pesimista por producto |
| [0003](adr/0003-fefo-y-stock-por-lote.md) | Stock por lote y consumo FEFO |
| [0004](adr/0004-flyway-para-migraciones.md) | Flyway como dueño del esquema |
| [0005](adr/0005-aplicacion-de-escritorio-webview2.md) | Escritorio Windows con WebView2 sobre la misma web |
| [0006](adr/0006-modulo-de-verificacion-independiente.md) | Módulo de verificación separado de producción |
| [0007](adr/0007-comandos-de-servicio-y-archunit.md) | Comandos de servicio y pruebas de arquitectura con ArchUnit |
| [0008](adr/0008-paginacion-sql-y-restricciones-de-integridad.md) | Paginación en SQL y restricciones de integridad en la base |
| [0009](adr/0009-api-rest-v1-y-problem-details.md) | API REST `/api/v1` con errores RFC 7807 |
| [0010](adr/0010-observabilidad-prometheus-y-reconciliacion.md) | Observabilidad con Prometheus y conciliación de movimientos |

Los incidentes de operación —restauración verificada, esperas por `SELECT ... FOR UPDATE`, conciliación de stock y rotación de credenciales— se resuelven siguiendo el [runbook de incidentes](RUNBOOK-INCIDENTES.md).

## 10. Deuda técnica y hoja de ruta

| Área | Deuda actual | Impacto | Próximo paso |
| --- | --- | --- | --- |
| Paginación | Resuelto: los listados (ventas, movimientos, bodega, productos e historial de producto) paginan y filtran en SQL con `Page`/`Pageable`; `queries.stock()` sigue cargando el catálogo completo para el CSV y las métricas del tablero | El HTML ya no depende del tamaño del histórico; quedan dos lecturas agregadas de catálogo completo | Evaluar paginación por cursor si crece el volumen y cachear las métricas del tablero |
| API y documentación | Resuelto: `/api/v1` con paginación, RFC 7807, OpenAPI/Swagger y auditoría de autorización por ruta | — | Mantener el contrato y la tabla de `AutorizacionTest` al agregar endpoints |
| Reportes | Resuelto: reporte ejecutivo con valorización, vencimientos y CSV neutralizado contra fórmulas | — | Validar las fórmulas del reporte con el negocio |
| Operación y calidad | Resuelto: Prometheus/Grafana con perfil `observability`, dashboards versionados, logs correlacionados por `requestId`, umbral JaCoCo (87 % líneas / 83 % instrucciones) y SpotBugs con `failOnError=true` | — | Mantener el dashboard y los umbrales al agregar métricas o pruebas; ver [OBSERVABILIDAD.md](OBSERVABILIDAD.md) |
| Acoplamiento | Resuelto: `InventoryService` usa comandos de `cl.emporio.service.command` y `BusinessClock`; `ArchitectureRulesTest` impide retrocesos | — | Mantener los comandos al agregar operaciones |
| Bloqueo | El lock es por producto y sin timeout ni reintento | Serializa ventas de ubicaciones distintas; una transacción lenta bloquea | Medir contención y evaluar locks por lote o reintentos |
| Migraciones | `V1` crea el esquema, `V2` conserva los índices originales y `V3` agrega los `CHECK` y los índices nuevos; los tests H2 usan `create-drop` con Flyway apagado | La ruta Flyway se prueba en `SqlConstraintsTest` (H2) y en `MariaDbSmokeIT`/`MariaDbFullFlowIT` (Testcontainers) | Mantener las migraciones inmutables y repetir la verificación SQL en cada cambio de esquema |
| Modelo | `category`, `payment_method` y `kind` tienen `CHECK` en `V3` (el resto de las reglas numéricas ya estaba en `V1`) | Datos fuera de dominio quedan rechazados por la base, no solo por Java | `SqlConstraintsTest` cubre los rechazos; revisar casos nuevos al agregar enums |
| Escritorio | Envoltorio C# simple, dependiente de WebView2 y del paquete local | Sin actualización automática ni multiplataforma | Documentar el empaquetado, evaluar firma y actualizador |

El acoplamiento de `InventoryService` con los formularios y el uso de `LocalDate.now()` en `Lot` quedaron resueltos: los comandos viven en `cl.emporio.service.command`, las plantillas reciben `today` y la suite incluye pruebas con `BusinessClock` de fecha fija y reglas ArchUnit que impiden retrocesos.

Las capacidades de la etapa 1 —API REST, reporte ejecutivo, observabilidad y pruebas de integración— quedaron integradas: la suite rápida corre con H2, `ArchitectureRulesTest` cubre todas las capas (incluida `api` y los reportes), JaCoCo exige 87 %/83 % y SpotBugs debe quedar en cero. `MariaDbSmokeIT` y `MariaDbFullFlowIT` fijan el comportamiento sobre MariaDB 11.4 real con Testcontainers y el job de CI los ejecuta juntos con `-Dgroups=mariadb-it -DexcludedGroups=`.

La paginación SQL de la etapa 2 también quedó integrada: ventas, movimientos, bodega, productos e historial de producto usan `Page`/`Pageable` con filtros en la base, mientras el CSV y las métricas del tablero siguen sobre el catálogo completo. La hoja de ruta razonable es: (1) reducir el bloqueo grueso por producto y evaluar locks por lote o reintentos; (2) evaluar paginación por cursor y cacheo de métricas si crece el volumen; (3) mantener el endurecimiento del esquema con `CHECK` e índices; (4) evaluar devoluciones parciales, facturación y otras funciones como producto nuevo, no como deuda oculta; y (5) mantener el dashboard y los umbrales al agregar métricas o pruebas. El detalle de código está en `InventoryService.java`, `InventoryQueries.java`, `EmporioController.java`, `ApiInventoryController.java`, `ReportesService.java`, `SecurityConfig.java` y las migraciones `V1`/`V2`/`V3`; las pruebas, en `verification/src/test/java/cl/emporio/`.

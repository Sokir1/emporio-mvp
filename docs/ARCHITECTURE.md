# Arquitectura de Emporio

Emporio es un sistema de ventas, inventario y bodega para el Emporio Frutos Secos y Quesos / Comercializadora Ángel, en Ovalle. Este documento describe los actores, los contenedores, el modelo de datos, los flujos críticos y las reglas de dependencia del código. Se escribió contrastando `Backend/src/main/java`, la migración `V1__inventario.sql` y las plantillas de `Frontend`; las decisiones se registran en [`docs/adr/`](adr/) y el diccionario de columnas en [`docs/MODELO-DE-DATOS.md`](MODELO-DE-DATOS.md).

## 1. Contexto y actores

El sistema atiende un negocio con dos perfiles. La administración mantiene el catálogo y la bodega; ventas consulta existencias y registra ventas. No hay integración con sistemas externos: la única dependencia de datos es MariaDB y la exportación CSV se genera desde la propia aplicación.

```mermaid
flowchart LR
    Admin([Administración]) --> Emporio[Sistema Emporio]
    Ventas([Ventas]) --> Emporio
    Emporio --> DB[(MariaDB)]
    Emporio --> CSV[Reporte CSV]
```

| Actor | Rol | Qué puede hacer |
| --- | --- | --- |
| Administración | `ADMIN` | Catálogo, entradas, traslados, ajustes, calidad, ubicaciones, proveedores, usuarios y anulación de ventas. También vende y consulta |
| Ventas | `VENTAS` | Consultar resumen, productos, bodega, alertas e historial; registrar ventas; cambiar su propia contraseña |

El primer administrador se crea al arrancar (`Bootstrap`) solo si la tabla `app_users` está vacía y existe `ADMIN_PASSWORD`. El resto de las cuentas las crea la administración desde `/usuarios`. El reloj de negocio (`BusinessClock`) fija la zona `America/Santiago`, de modo que “hoy” y la fecha de las ventas no dependen de la zona del servidor.

## 2. Contenedores

```mermaid
flowchart LR
    Browser[Navegador] --> Security[Spring Security]
    Desktop[Emporio.exe<br/>WebView2] --> Security
    Security --> MVC[EmporioController]
    MVC --> Views[16 plantillas Thymeleaf]
    MVC --> Service[InventoryService]
    MVC --> Queries[InventoryQueries]
    MVC -.->|lecturas directas| Repos[Repositorios JPA]
    Service --> Repos
    Queries --> Repos
    Repos -->|Hibernate valida| DB[(MariaDB 11.x)]
    Flyway[Flyway] -->|V1__inventario.sql| DB
```

| Contenedor | Tecnología | Responsabilidad |
| --- | --- | --- |
| Web | Spring MVC + Thymeleaf | Renderiza el HTML en el servidor; cada formulario es un `POST` con CSRF; el éxito redirige y los errores de validación vuelven a la vista |
| Escritorio | C# WinForms + WebView2 | Abre la misma web en una ventana, inicia el backend local y ofrece respaldo y apagado |
| Servicios | Spring `@Service` | `InventoryService` concentra las escrituras de stock; `InventoryQueries` arma las vistas de lectura |
| Persistencia | Spring Data JPA + Hibernate | Repositorios, entidades y bloqueo pesimista; `open-in-view=false` |
| Base de datos | MariaDB | Estado durable; el esquema lo crea y versiona Flyway |
| Migraciones | Flyway | Aplica `V1__inventario.sql` al arrancar; Hibernate solo valida |

No hay una API REST pública ni una SPA. El escritorio no reimplementa pantallas: el paquete Windows incluye Java y MariaDB locales y el lanzador `Escritorio/Emporio.ps1` arranca el backend en `127.0.0.1`. El módulo `verification` es infraestructura de pruebas y Docker Compose es una vía de despliegue local; ninguno forma parte del runtime web.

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

## 5. Capas y reglas de dependencia

| Capa | Responsabilidad | Regla |
| --- | --- | --- |
| `controller` | Rutas MVC, binding de formularios, mensajes flash, códigos HTTP | No implementa reglas de stock; delega escrituras en el servicio |
| `service` | Validaciones de dominio, transacciones, bloqueos, auditoría y consultas de lectura | `InventoryService` es el único punto de escritura de stock |
| `repository` | Consultas Spring Data y bloqueo pesimista | Sin lógica de negocio |
| `model` | Entidades JPA y `Lot.isExpired(LocalDate)` | Sin dependencias de Spring MVC; recibe la fecha del `BusinessClock` |

`InventoryService` está anotado `@Transactional`: cada operación pública abre una transacción y cualquier `BusinessException` la revierte. Concentra las escrituras porque una venta debe validar, bloquear, descontar y auditar de forma atómica. Si un controlador guardara un `Lot` directamente, se saltaría el bloqueo del producto y no dejaría `Movement`; por eso `InventoryQueries` es de solo lectura y ningún otro servicio escribe stock.

`InventoryService` recibe comandos inmutables del paquete `cl.emporio.service.command` (`ProductCommand`, `ReceiveLotCommand`, `SellCommand`, `TransferCommand`, `AdjustStockCommand`, `QualityChangeCommand`, `CancelSaleCommand`, `UserCommand`, etc.). `EmporioController` conserva los `Forms` con sus anotaciones de Bean Validation y los traduce con `FormCommands` antes de llamar al servicio; así la dependencia va siempre de controller a service y el servicio puede reutilizarse fuera de la web. `Bootstrap` también usa un `UserCommand` directo.

Los vencimientos no leen el reloj del sistema. `Lot.isExpired(LocalDate today)` recibe la fecha de `BusinessClock`, que es la única fuente de "hoy" y "ahora" para stock, alertas y auditoría. Un lote que vence hoy sigue siendo vendible (la comparación es estrictamente anterior); las plantillas reciben `today` como atributo de modelo y llaman al método con esa fecha.

Hay una desviación consciente de la separación estricta: `EmporioController` inyecta repositorios para lecturas de detalle y catálogos, en lugar de pasar todo por un servicio. Es una simplificación aceptable mientras las lecturas sean simples. Las reglas de dependencia se verifican con ArchUnit en `ArchitectureRulesTest`: `service` no depende de `controller` ni `web`; `model` no depende de `controller`, `web`, `service` ni `repository`; y `repository` no depende de `controller` ni `service`.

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

- **Público:** `/login`, `/assets/**`, `/error`.
- **Autenticado:** `/`, `/productos`, `/bodega`, `/alertas`, `/movimientos`, `/ventas`, `/mi-cuenta/clave`.
- **Solo `ADMIN`:** alta, edición y archivado de productos, `/entradas/**`, `/bodega/trasladar`, `/bodega/ajustar`, `/bodega/calidad`, `/ubicaciones/**`, `/proveedores/**`, `/usuarios/**` y `/ventas/*/anular`.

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

## 10. Deuda técnica y hoja de ruta

| Área | Deuda actual | Impacto | Próximo paso |
| --- | --- | --- | --- |
| Paginación | `queries.stock()` carga todos los productos y lotes; las listas usan `findTop100/200` y el historial de producto se corta en 100 | Memoria y latencia crecen con el histórico | Paginar en SQL y filtrar en la base, no en memoria |
| Operación y calidad | Resuelto: Prometheus/Grafana con perfil `observability`, dashboards versionados, logs correlacionados por `requestId`, umbral JaCoCo (87 % líneas / 83 % instrucciones) y SpotBugs con `failOnError=true` | — | Mantener el dashboard y los umbrales al agregar métricas o pruebas; ver [OBSERVABILIDAD.md](OBSERVABILIDAD.md) |
| Bloqueo | El lock es por producto y sin timeout ni reintento | Serializa ventas de ubicaciones distintas; una transacción lenta bloquea | Medir contención y evaluar locks por lote o reintentos |
| Migraciones | Solo existe `V1`; los tests H2 usan `create-drop` con Flyway apagado | La migración real solo se prueba contra MariaDB | Probar Flyway en Testcontainers y agregar `V2` cuando cambie el esquema |
| Modelo | `payment_method` y `kind` se validan en Java, no con `CHECK`; el total no se verifica en SQL | Datos inconsistentes si se escribe fuera de la app | Endurecer con restricciones y pruebas de integridad |
| Escritorio | Envoltorio C# simple, dependiente de WebView2 y del paquete local | Sin actualización automática ni multiplataforma | Documentar el empaquetado, evaluar firma y actualizador |

El acoplamiento de `InventoryService` con los formularios y el uso de `LocalDate.now()` en `Lot` quedaron resueltos: los comandos viven en `cl.emporio.service.command`, las plantillas reciben `today` y la suite incluye pruebas con `BusinessClock` de fecha fija y reglas ArchUnit que impiden retrocesos.

La hoja de ruta razonable es: (1) cerrar la base de pruebas de dominio y web, con cobertura y CI en Java 21; (2) mejorar la operación con Docker, healthchecks, respaldos y métricas; (3) paginar y filtrar consultas; (4) reducir el bloqueo grueso por producto y evaluar locks por lote o reintentos; (5) evaluar devoluciones parciales, facturación y otras funciones como producto nuevo, no como deuda oculta. El detalle de código está en `InventoryService.java`, `InventoryQueries.java`, `EmporioController.java`, `SecurityConfig.java` y `V1__inventario.sql`; las pruebas, en `verification/src/test/java/cl/emporio/`.

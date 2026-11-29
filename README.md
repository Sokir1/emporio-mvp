# Emporio · Ventas, inventario y bodega

![Java](https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-3.5.6-6DB33F?logo=springboot&logoColor=white)
![Thymeleaf](https://img.shields.io/badge/Thymeleaf-3.1-005F0F?logo=thymeleaf&logoColor=white)
![MariaDB](https://img.shields.io/badge/MariaDB-11.4-003545?logo=mariadb&logoColor=white)
![Docker](https://img.shields.io/badge/Docker-Compose-2496ED?logo=docker&logoColor=white)
[![CI](https://github.com/Sokir1/emporio-mvp/actions/workflows/ci.yml/badge.svg)](https://github.com/Sokir1/emporio-mvp/actions/workflows/ci.yml)
![Licencia MIT](https://img.shields.io/badge/licencia-MIT-3c873a)

Sistema de ventas e inventario para el **Emporio Frutos Secos y Quesos / Comercializadora Ángel** (Ovalle, Chile). Registra ventas, descuenta existencias por lote con FEFO, controla vencimientos, retenciones y traslados, y deja trazabilidad de cada cambio de stock. La interfaz web está hecha con Thymeleaf; una aplicación Windows con WebView2 muestra esa misma web y administra el arranque local.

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
        Views[Plantillas Thymeleaf]
        Service[InventoryService<br/>escritura transaccional]
        Queries[InventoryQueries<br/>lecturas]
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
    MVC -.->|lecturas directas| Repos
    Service --> Repos
    Queries --> Repos
    Repos --> DB
    Flyway -->|crea y versiona el esquema| DB
```

Thymeleaf renderiza en el servidor: los formularios son `POST` con CSRF y la respuesta es una redirección. No hay una API REST separada. La aplicación de escritorio no reimplementa la interfaz: abre la misma web en WebView2 contra el backend local. Flyway crea el esquema y Hibernate lo valida (`ddl-auto=validate`).

## Cómo correrlo

### Docker Compose (3 comandos)

```powershell
git clone https://github.com/Sokir1/emporio-mvp.git
cd emporio-mvp
docker compose up -d --build
```

Cuando `docker compose ps` muestre el servicio `app` como `healthy`, abre <http://127.0.0.1:8080>. Sin `.env`, el stack usa las credenciales de desarrollo conocidas de `docker-compose.yml`; para claves propias, copia `.env.example` a `.env` antes de levantar. El administrador inicial se crea al arrancar con `ADMIN_PASSWORD`; los detalles de variables, respaldos y producción están en [docs/DESPLIEGUE.md](docs/DESPLIEGUE.md).

**Qué está verificado:** la compilación del backend y la suite de `verification` con H2 se ejecutaron en este repositorio con el Maven Wrapper (ver [Verificación](#verificación)). La ruta Docker requiere Docker Desktop y se comprueba con los comandos de `docs/DESPLIEGUE.md`; la suite rápida no levanta contenedores, mientras que las pruebas etiquetadas `mariadb-it` usan Testcontainers y se ejecutan aparte.

### Vía manual con Maven

Requisitos: JDK 21 o superior, una instancia de MariaDB 11.x y el Maven Wrapper incluido en el repositorio (no hace falta instalar Maven). Crea una base `emporio` con codificación `utf8mb4` y un usuario con permisos para aplicar las migraciones y operar sobre ella.

```powershell
.\mvnw.cmd -B -f Backend/pom.xml clean package

$env:DB_URL = 'jdbc:mariadb://127.0.0.1:3306/emporio'
$env:DB_USER = 'emporio_app'
$env:DB_PASSWORD = 'tu_clave_local'
$env:ADMIN_PASSWORD = 'elige_una_clave_inicial_de_12_o_mas_caracteres'

java -jar Backend/target/emporio-1.0.0.jar
```

En Linux o macOS usa `./mvnw` y `export` en lugar de `$env:`. Abre <http://127.0.0.1:8080>; el usuario inicial es `admin` y la contraseña es la que definiste en `ADMIN_PASSWORD`. Esa clave se usa solo al crear la primera cuenta: si la base ya tiene usuarios, no reemplaza una contraseña existente. La contraseña debe tener entre 12 caracteres y 72 bytes.

Flyway crea el esquema, Hibernate lo valida y la aplicación escucha en `127.0.0.1:8080` por defecto. Las credenciales se configuran por variables de entorno y no se guardan en Git.

## Verificación

```powershell
.\mvnw.cmd -f verification/pom.xml verify
```

El módulo `verification` compila las fuentes reales de `Backend/src/main/java`, carga las vistas de `Frontend` y ejecuta las pruebas con H2 en memoria; no necesita MariaDB ni Docker. Al terminar deja el reporte de cobertura JaCoCo en `verification/target/site/jacoco/index.html`.

Para ejecutar las mismas pruebas contra MariaDB, apunta las variables a una base de pruebas **vacía y exclusiva** (las pruebas vacían tablas de inventario):

```powershell
$env:TEST_DB_URL = 'jdbc:mariadb://127.0.0.1:3307/emporio_test'
$env:TEST_DB_USER = 'emporio_test'
$env:TEST_DB_PASSWORD = 'tu_clave_de_pruebas'

.\mvnw.cmd -f verification/pom.xml test -Dtest.profile=maria-test
```

Las pruebas de integración etiquetadas `mariadb-it` usan Testcontainers y se ejecutan aparte; los comandos y la diferencia entre pruebas rápidas e integración están en [docs/BUILD.md](docs/BUILD.md). GitHub Actions compila y ejecuta estas verificaciones en entornos aislados.

## Estructura

| Ruta | Contenido |
| --- | --- |
| `Backend/` | Proyecto Spring Boot: configuración, controladores, servicios, entidades, repositorios y migraciones Flyway |
| `Backend/src/main/resources/db/migration/` | Migraciones versionadas del esquema (`V1__inventario.sql` y `V2__constraints_y_indices.sql`) |
| `Frontend/` | 16 plantillas Thymeleaf, CSS, JavaScript y la marca SVG |
| `Escritorio/` | Código C# de Windows Forms + WebView2, abridores y scripts de arranque, respaldo y parada |
| `verification/` | Módulo Maven independiente que compila las fuentes de `Backend` y ejecuta las pruebas del sistema sobre H2 o MariaDB |
| `docs/` | Arquitectura, ADRs, modelo de datos, compilación, despliegue y guía del escritorio |
| `docs/adr/` | Decisiones de arquitectura en formato MADR |
| `.github/workflows/ci.yml` | Compilación y verificación continuas |
| `docker-compose.yml` y `Backend/Dockerfile` | Arranque de la aplicación y MariaDB con Docker Compose |

## Alcance y limitaciones

- Las ventas son **registros internos**: no emiten boletas ni facturas del SII. El sistema no es un punto de venta fiscal.
- No integra balanzas, códigos de barras, órdenes de compra ni devoluciones parciales. La anulación devuelve la venta completa a sus lotes originales.
- Ventas, movimientos, bodega, productos e historial de producto están paginados en SQL (20 registros por página, máximo 100) y aceptan filtros por texto, fecha, estado, tipo, calidad o ubicación según la pantalla. La exportación CSV y las métricas del tablero siguen resolviéndose sobre el catálogo completo.
- Una instalación atiende un negocio; las ubicaciones son lugares de bodega, no sucursales. Los roles disponibles son `ADMIN` y `VENTAS`.
- No hay tablero de métricas ni observabilidad configurada, y las alertas son solo de pantalla (reposición y vencimiento), sin notificaciones externas.
- La aplicación de escritorio es Windows: depende del paquete local, de Java y de WebView2 Runtime. La web puede ejecutarse en otro sistema operativo.
- La cobertura de pruebas está en ampliación; no hay umbral de cobertura que bloquee el build.

La validación con las personas del negocio, su catálogo y sus reglas operativas sigue siendo necesaria antes de usar el sistema como registro único.

## Documentación

- [Arquitectura](docs/ARCHITECTURE.md): contexto, contenedores, modelo de datos, flujos y concurrencia.
- [Modelo de datos](docs/MODELO-DE-DATOS.md): diccionario de todas las tablas y columnas.
- [Decisiones de arquitectura](docs/adr/): seis ADR en formato MADR.
- [Compilación y pruebas](docs/BUILD.md): build, pruebas rápidas, MariaDB/Testcontainers y JaCoCo.
- [Seguridad](docs/SEGURIDAD.md): modelo de amenazas, controles, CSRF, límite de intentos y rotación de credenciales.
- [Despliegue con Docker](docs/DESPLIEGUE.md): variables, puertos, respaldos y producción.
- [Aplicación de escritorio](docs/ESCRITORIO.md): compilación del paquete Windows y estructura del ZIP.
- [Contribución](CONTRIBUTING.md): puesta en marcha, reglas de cambio y checklist de PR.

## Licencia y procedencia

Código distribuido bajo licencia **MIT** ([LICENSE](LICENSE)). Las bibliotecas de
WebView2 conservan sus [licencias](Escritorio/dependencias/webview2/LICENSE.txt) y
avisos originales, y el logo/marca del negocio no se cede con la licencia del
código. La entrega original publicada sin modificaciones queda en el tag
[v1.0.0](https://github.com/Sokir1/emporio-mvp/releases/tag/v1.0.0).

Repositorio de portafolio: [Sokir1](https://github.com/Sokir1).

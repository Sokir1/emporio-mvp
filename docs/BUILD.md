# Compilación y verificación de Emporio

Guía reproducible para compilar el backend, correr las pruebas rápidas (H2), ejecutar la
integración real contra MariaDB con Testcontainers, generar el reporte de cobertura y armar el jar.

## Requisitos

- **JDK 21 o superior** (`java -version`). El build compila con `--release 21`.
- **Maven Wrapper**: no hace falta instalar Maven; se usa `.\mvnw.cmd` (Windows) o `./mvnw`
  (Linux/macOS). La primera ejecución descarga Apache Maven 3.9.9.
- **Docker** solo para las pruebas de integración con MariaDB. Las pruebas rápidas y el
  empaquetado no necesitan Docker.

## Módulos

- `Backend/`: la aplicación Spring Boot. Genera el jar ejecutable.
- `verification/`: compila las mismas fuentes de `Backend/src/main/java` en un módulo aparte y
  ejecuta allí las pruebas. Existe para medir cobertura y correr verificación sobre el código
  final sin agregar dependencias de test a la aplicación.

## Compilar y empaquetar

```powershell
.\mvnw.cmd -B -ntp -f Backend/pom.xml clean package
```

Resultado: `Backend/target/emporio-3.0.0.jar` (jar ejecutable de Spring Boot). El build-info queda
en `Backend/target/classes/META-INF/build-info.properties` y el jar se ejecuta con:

```powershell
java -jar Backend/target/emporio-3.0.0.jar
```

`package` no ejecuta SpotBugs.

## Pruebas rápidas (H2, sin Docker)

```powershell
.\mvnw.cmd -B -ntp -f verification/pom.xml verify
```

Usa el perfil `test` (`verification/src/test/resources/application-test.properties`) con H2 en
memoria. Los tests etiquetados `mariadb-it` quedan excluidos por defecto: el build rápido no
levanta contenedores ni necesita el daemon de Docker encendido. El `verify` exige además el
umbral JaCoCo y deja el reporte en `verification/target/site/jacoco/`.

En la corrida del **2026-12-01** (rama `mejoras-2026-11-30`) la suite rápida reporta **276 tests, 0
fallos, 0 errores** en **34 suites**, sobre **105 clases analizadas**, con **90,87 % de líneas**
(1.682 de 1.851), **88,37 % de instrucciones** (11.229 de 12.707) y **68,47 % de ramas**
(710 de 1.037).

## Pruebas de integración con MariaDB (Testcontainers)

Las pruebas `MariaDbSmokeIT` y `MariaDbFullFlowIT` arrancan un contenedor `mariadb:11.4` con
Testcontainers, apuntan Spring Boot a esa base mediante `@DynamicPropertySource` y dejan que
Flyway aplique las migraciones reales de `Backend/src/main/resources/db/migration`. No hace falta
una base externa, credenciales ni variables de entorno.

### Requisitos

- **JDK 21 o superior** y el Maven Wrapper.
- **Docker en ejecución** (`docker info` debe responder). En Linux, el usuario que corre Maven
  necesita acceso al socket de Docker.
- **Docker Engine ≥ 25** (API ≥ 1.44). El módulo fija Testcontainers `1.21.4`, que negocia esa
  API; se verificó con Docker Desktop 29.9.2.
- La primera ejecución descarga la imagen `mariadb:11.4` y `testcontainers/ryuk` (unos 100 MB).

### Comando

```powershell
.\mvnw.cmd -B -ntp -f verification/pom.xml test "-Dgroups=mariadb-it" "-DexcludedGroups="
```

- `-Dgroups=mariadb-it` selecciona **solo** los tests con `@Tag("mariadb-it")`.
- `-DexcludedGroups=` limpia la exclusión por defecto de esa misma etiqueta. Ambas son
  properties de `verification/pom.xml`, por lo que el `-D` sí las reemplaza.
- El `maven-surefire-plugin` incluye explícitamente las clases `*IT` (por defecto Surefire solo
  descubre `*Test`, `Test*`, `*Tests` y `*TestCase`). La etiqueta sigue manteniéndolas fuera
  del build rápido.
- Se usa la fase `test`, no `verify`: esta corrida ejecuta solo las pruebas etiquetadas y no
  puede cumplir el umbral JaCoCo (87 %/83 %), que pertenece a la suite rápida completa. La
  cobertura se mide con `clean verify` sin `-Dgroups`.

Salida esperada (recortada):

```text
[INFO] Running Humo de MariaDB real (Testcontainers)
[INFO] Testcontainers version: 1.21.4
[INFO] Connected to docker: Server Version: 29.9.2, API Version: 1.56
[INFO] Creating container for image: mariadb:11.4
[INFO] Flyway ... Successfully applied 3 migrations to schema `emporio_it`, now at version v3
[INFO] Tests run: 1, Failures: 0, Errors: 0, Skipped: 0 -- in Humo de MariaDB real (Testcontainers)
[INFO] Running Flujo completo sobre MariaDB 11.4 real (Testcontainers)
[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0 -- in Flujo completo sobre MariaDB 11.4 real (Testcontainers)
[INFO] BUILD SUCCESS
```

`Tests run: 5` en total es esperado: una prueba de humo y cuatro del flujo completo. Para ver la
imagen descargarse antes del test, opcionalmente:

```powershell
docker pull mariadb:11.4
```

### Qué cubre cada prueba

`MariaDbSmokeIT` (paquete `cl.emporio.web`) verifica sobre MariaDB 11.4 real:

1. Que Flyway cree el esquema (`flyway_schema_history` con migraciones exitosas y
   `hibernate.ddl-auto=validate`, sin `create-drop`).
2. Que `InventoryService` registre un producto, una ubicación y un lote de 10 kg.
3. Que una venta de 0.250 kg calcule un total de $250, descuente el lote a 9.750 kg y escriba
   una línea de venta y un movimiento `VENTA`.
4. Que los datos queden consultables con SQL directo (`JdbcTemplate`) en la misma base.

`MariaDbFullFlowIT` amplía la cobertura sobre el motor real:

1. Flyway crea el esquema desde `V1`/`V2`/`V3` y Hibernate arranca con `ddl-auto=validate` contra
   MariaDB 11.4, sin `create-drop`.
2. FEFO multi-lote: consume primero el lote que vence antes, deja al final el lote sin
   vencimiento y revierte por completo una venta sin stock (sin venta, líneas ni movimientos a
   medias).
3. Bloqueo pesimista real: 8 hilos venden los mismos productos en orden invertido; exactamente
   3 ventas caben en el stock y las demás revierten sin deadlocks ni cantidades negativas.
4. `cancelSale` restituye cada tramo al lote original, marca la venta una sola vez y mantiene
   `sum(movements.quantity) == lots.quantity`.

### En CI

El job **Integración con MariaDB** de `.github/workflows/ci.yml` corre exactamente el comando
anterior en `ubuntu-latest`, donde Docker ya está disponible. Antes comprueba `docker info` y
descarga `mariadb:11.4` para que el log muestre la imagen usada. El contenedor lo administra
Testcontainers y se destruye al terminar la JVM, así que no hay puerto fijo ni limpieza manual.
El job tiene `timeout-minutes: 20`; el caché de Maven de `setup-java` evita volver a bajar
dependencias entre corridas.

### Si no querés Testcontainers

El perfil `maria-test` (`-Dtest.profile=maria-test` + `TEST_DB_URL`, `TEST_DB_USER`,
`TEST_DB_PASSWORD`) sigue disponible para apuntar la suite a una MariaDB levantada aparte. El
CI no lo usa: la vía con Testcontainers es la que garantiza una base limpia y aislada en cada
corrida.

## Cobertura (JaCoCo)

```powershell
.\mvnw.cmd -B -ntp -f verification/pom.xml clean verify
```

El reporte HTML queda en `verification/target/site/jacoco/index.html` y los datos en
`verification/target/jacoco.exec`. La cobertura se mide sobre las fuentes reales del `Backend`
porque `verification` las compila directamente.

`verify` ejecuta `jacoco:check` con una regla de **bundle**: 87 % de líneas y 83 % de
instrucciones como mínimo. Son los valores verificados de la suite actual redondeados hacia
abajo; una regresión real de cobertura rompe el build.

## Análisis estático (SpotBugs)

```powershell
.\mvnw.cmd -B -ntp -f Backend/pom.xml clean verify
```

SpotBugs corre en la fase `verify` con `effort=Max` y `threshold=Medium`; el reporte XML queda en
`Backend/target/spotbugsXml.xml`. Está configurado con `failOnError=true`: el análisis debe
quedar en **0 bugs** y cualquier hallazgo nuevo rompe el build. `Backend/spotbugs-exclude.xml`
solo documenta falsos positivos justificados (el `EntityManager` inyectado en servicios
`@Transactional` y las listas de los DTO, que se copian a vistas inmutables).

## Versiones

| Componente | Versión |
| --- | --- |
| Java (release) | 21 |
| Spring Boot | 3.5.6 |
| maven-surefire-plugin | 3.5.4 |
| spotbugs-maven-plugin | 4.8.6.8 |
| jacoco-maven-plugin | 0.8.16 |
| Testcontainers | 1.21.4 (property `testcontainers.version`) |
| Awaitility | 4.2.2 (BOM de Spring Boot) |

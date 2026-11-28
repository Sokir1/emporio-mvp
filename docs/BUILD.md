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

Resultado: `Backend/target/emporio-1.0.0.jar` (jar ejecutable de Spring Boot). El build-info queda
en `Backend/target/classes/META-INF/build-info.properties` y el jar se ejecuta con:

```powershell
java -jar Backend/target/emporio-1.0.0.jar
```

`package` no ejecuta SpotBugs.

## Pruebas rápidas (H2, sin Docker)

```powershell
.\mvnw.cmd -B -ntp -f verification/pom.xml test
```

Usa el perfil `test` (`verification/src/test/resources/application-test.properties`) con H2 en
memoria. Los tests etiquetados `mariadb-it` quedan excluidos por defecto.

## Pruebas de integración con MariaDB (Testcontainers)

Primero verificá que el daemon de Docker esté disponible (`docker info`). Después:

```powershell
.\mvnw.cmd -B -ntp -f verification/pom.xml clean verify "-Dgroups=mariadb-it" "-DexcludedGroups="
```

- `-Dgroups=mariadb-it` pide ejecutar **solo** los tests con `@Tag("mariadb-it")`.
- `-DexcludedGroups=` limpia la exclusión por defecto de esos mismos tests.
- Sin `-Dgroups=mariadb-it`, esos tests no se ejecutan y el build no levanta contenedores.

Un test de integración debe etiquetarse así y arrancar el contenedor explícitamente:

```java
@Tag("mariadb-it")
@SpringBootTest
@Testcontainers
@ActiveProfiles("maria-test")
class MiIntegracionMariaDbTest {

    @Container
    static final MariaDBContainer<?> MARIADB = new MariaDBContainer<>("mariadb:11.4");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MARIADB::getJdbcUrl);
        registry.add("spring.datasource.username", MARIADB::getUsername);
        registry.add("spring.datasource.password", MARIADB::getPassword);
    }
}
```

> Actualmente no hay tests etiquetados `mariadb-it` en el repositorio; el comando anterior
> termina en `BUILD SUCCESS` ejecutando 0 tests. La infraestructura (dependencias de
> Testcontainers, Awaitility y filtros de Surefire) ya está lista para cuando se agreguen.

## Cobertura (JaCoCo)

```powershell
.\mvnw.cmd -B -ntp -f verification/pom.xml clean verify
```

El reporte HTML queda en `verification/target/site/jacoco/index.html` y los datos en
`verification/target/jacoco.exec`. La cobertura se mide sobre las fuentes reales del `Backend`
porque `verification` las compila directamente.

## Análisis estático (SpotBugs)

```powershell
.\mvnw.cmd -B -ntp -f Backend/pom.xml verify
```

SpotBugs corre en la fase `verify` con `effort=Max` y `threshold=Medium`; el reporte XML queda en
`Backend/target/spotbugsXml.xml`. Está configurado como informativo: no corta el build
(`failOnError=false`), aunque el análisis sí reporta los hallazgos en la consola.

## Versiones

| Componente | Versión |
| --- | --- |
| Java (release) | 21 |
| Spring Boot | 3.5.6 |
| maven-surefire-plugin | 3.5.4 |
| spotbugs-maven-plugin | 4.8.6.8 |
| jacoco-maven-plugin | 0.8.16 |
| Testcontainers | 1.21.3 (BOM de Spring Boot) |
| Awaitility | 4.2.2 (BOM de Spring Boot) |

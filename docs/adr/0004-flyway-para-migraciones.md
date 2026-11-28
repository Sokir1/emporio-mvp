# 0004 · Flyway para migraciones

- **Estado:** aceptado
- **Fecha:** 2026-11-28
- **Decisores:** equipo de Emporio
- **Ámbito:** esquema de base de datos

## Contexto y problema

La aplicación usa MariaDB y Spring Data JPA. El esquema tiene claves foráneas, `CHECK`, índices y tipos `DECIMAL` que deben existir antes de que Hibernate valide las entidades. La instalación puede ser nueva (una base vacía) o una actualización de una instalación existente; en ambos casos el esquema debe quedar en el mismo estado sin pasos manuales olvidados.

El problema es decidir quién es dueño del esquema: Hibernate, un script manual o una herramienta de migraciones. También importa que el arranque falle de forma clara si la base no coincide con las entidades, en lugar de modificar tablas silenciosamente en producción.

## Opciones consideradas

1. **`spring.jpa.hibernate.ddl-auto=update`.** Hibernate crea y altera tablas al arrancar. Es cómodo en desarrollo, pero no versiona cambios, no controla el orden y puede dejar esquemas distintos entre instalaciones.
2. **Scripts SQL manuales.** Se ejecutan a mano en cada instalación. Dependen de la memoria del operador y no hay registro de qué se aplicó.
3. **Flyway.** Migraciones versionadas en el classpath, con una tabla de historial y aplicación automática al arrancar. Es el estándar de Spring Boot y funciona con MariaDB.
4. **Liquibase.** También versiona, con XML/YAML y más abstracción; para un esquema SQL sencillo agrega una capa que el equipo no necesita.

## Factores de decisión

- Reproducibilidad entre una instalación nueva y una actualización.
- Control del esquema en producción, sin cambios silenciosos de Hibernate.
- Capacidad de revisar el SQL y de saber qué versión está aplicada.
- Costo operativo bajo: el esquema debe quedar listo al arrancar.
- Ejercitar la migración real en las pruebas de MariaDB.

## Pros y contras de las opciones

| Opción | Ventajas | Costos |
| --- | --- | --- |
| `ddl-auto=update` | Cómodo en desarrollo | Sin historial, cambios impredecibles |
| Scripts manuales | Control total del DBA | Se olvidan y no hay registro |
| Flyway | Versionado, reproducible, integrado con Boot | Sin rollback automático |
| Liquibase | Abstracción y cambios portables | Más capa y formato para un esquema simple |

## Decisión

Se usa **Flyway** como dueño del esquema. La migración inicial `Backend/src/main/resources/db/migration/V1__inventario.sql` crea las ocho tablas, sus claves, `CHECK` e índices. `application.properties` configura `spring.flyway.enabled=true` y `spring.jpa.hibernate.ddl-auto=validate`: Flyway aplica lo pendiente y Hibernate solo comprueba que las entidades coincidan.

Las migraciones aplicadas no se editan. Cualquier cambio futuro del esquema se agrega como `V2__...sql`, `V3__...sql`, etc. El perfil de pruebas rápidas usa H2 con `ddl-auto=create-drop` y Flyway apagado por velocidad; el perfil `maria-test` y las pruebas de integración usan MariaDB con Flyway activo y `validate`, que es la única forma de ejercitar la migración real.

## Consecuencias

- **Positivas:** una instalación nueva queda igual que una actualizada; el historial de versiones queda en la base; el arranque falla si el esquema no coincide; funciona igual con Docker y con la instalación manual; el SQL es legible y revisable.
- **Negativas:** no hay scripts de rollback; cada cambio exige una migración nueva y una prueba contra MariaDB; la suite H2 no prueba Flyway, así que la cobertura real de la migración depende del perfil MariaDB/Testcontainers; una migración destructiva requiere una estrategia manual.
- **Seguimiento:** no tocar `V1`; agregar pruebas que levanten MariaDB con Flyway antes de un cambio de esquema. Si se necesita revertir, documentar el procedimiento y el respaldo, no improvisar un `DROP`.

## Notas de implementación

- `V1__inventario.sql` es inmutable una vez aplicado; los cambios van en una migración nueva.
- El perfil rápido H2 desactiva Flyway y usa `create-drop`; eso no prueba el SQL real.
- El perfil `maria-test` usa `ddl-auto=validate` y Flyway activo; es la comprobación válida del esquema.
- Antes de una migración destructiva, se documenta el respaldo y el procedimiento de vuelta atrás.

## Referencias

- `Backend/src/main/resources/db/migration/V1__inventario.sql`.
- `Backend/src/main/resources/application.properties`.
- `Backend/pom.xml` (`flyway-core`, `flyway-mysql`).
- `verification/src/test/resources/application-test.properties` y `application-maria-test.properties`.
- `docs/BUILD.md` y `docs/DESPLIEGUE.md`.

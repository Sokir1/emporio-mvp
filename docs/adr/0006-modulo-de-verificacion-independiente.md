# 0006 · Módulo de verificación independiente

- **Estado:** aceptado
- **Fecha:** 2026-11-28
- **Decisores:** equipo de Emporio
- **Ámbito:** pruebas y empaquetado

## Contexto y problema

El repositorio publica las fuentes de la entrega final de Emporio y necesita demostrar que esas fuentes compilan y que las reglas de inventario funcionan sin modificar el código de producción. El proyecto `Backend` tiene su propio `pom.xml` y su propio ciclo de vida; agregar pruebas allí mezclaría el artefacto que se distribuye con la infraestructura de verificación.

El problema es dónde viven las pruebas y cómo se ejecutan contra las fuentes reales. También hay que evitar que la verificación dependa de una instalación privada de MariaDB o de datos de producción.

## Opciones consideradas

1. **Pruebas dentro de `Backend/src/test`.** Es lo habitual, pero obliga a tocar el proyecto de producción para agregar dependencias y configuración de test, y mezcla el jar distribuible con la suite.
2. **Copiar las fuentes a un proyecto de pruebas.** Garantiza aislamiento, pero duplica código y se desactualiza en cuanto cambie producción.
3. **Un módulo Maven separado que apunte a `../Backend/src/main/java`.** Compila las fuentes reales con su propio classpath y sus propios tests, sin copiar ni modificar producción.
4. **Pruebas de caja negra contra el jar.** Requieren una base y un proceso externo, y no permiten probar servicios ni repositorios con facilidad.

## Factores de decisión

- Las pruebas deben ejecutarse sobre las fuentes reales, no sobre una copia.
- El proyecto distribuible no debe cargar dependencias de test ni configuración de CI.
- La suite debe poder correr en local y en GitHub Actions sin datos privados.
- La cobertura y los reportes deben quedar fuera del artefacto de producción.
- La duplicación de dependencias debe ser visible y controlada.

## Pros y contras de las opciones

| Opción | Ventajas | Costos |
| --- | --- | --- |
| Tests dentro de `Backend` | Un solo build y sin rutas relativas | Mezcla producción y test, toca el pom |
| Copia de fuentes | Aislamiento total | Se desactualiza y duplica código |
| Módulo que apunta a `Backend` | Fuentes reales sin copiar | Dependencias y versiones duplicadas |
| Caja negra contra el jar | Prueba el artefacto final | Requiere proceso y base externos |

## Decisión

Se crea **`verification/` como módulo Maven independiente**. Su `pom.xml` declara las mismas dependencias de Spring Boot, JPA, seguridad y Flyway que el backend, apunta `sourceDirectory` a `../Backend/src/main/java` y toma como recursos `../Backend/src/main/resources` y `../Frontend`. Los tests viven en `verification/src/test/java` y se ejecutan con `mvn -f verification/pom.xml verify`.

El módulo usa H2 en memoria para las pruebas rápidas y un perfil MariaDB (`maria-test`) para validar la migración real. No modifica `Backend`: el código de producción se compila tal como está. La compilación y la suite se ejecutan también en CI, y el build de verificación incorpora JaCoCo para el reporte de cobertura.

## Consecuencias

- **Positivas:** la verificación compila exactamente las fuentes publicadas; no se contamina el artefacto de producción; se pueden agregar dependencias de test sin tocar el pom del backend; el reporte de cobertura queda separado; el comando es reproducible en local y CI.
- **Negativas:** se duplican declaraciones de dependencias y versiones, con riesgo de deriva; hay dos ciclos de build; el módulo no es un artefacto de despliegue aunque el plugin de Spring Boot genere un jar; los tests dependen de rutas relativas al repositorio; la cobertura mide clases compiladas desde otra ruta y debe interpretarse con cuidado.
- **Seguimiento:** mantener sincronizadas las versiones con `Backend/pom.xml`; si la duplicación se vuelve un problema, evaluar un pom padre o un BOM compartido. No mover lógica de producción al módulo de verificación.

## Notas de implementación

- El módulo declara las mismas versiones de Spring Boot que el backend; una actualización debe tocar ambos poms.
- `sourceDirectory` y los `<resources>` usan rutas relativas al repositorio, no al directorio del módulo.
- Los tests rápidos usan H2; los de MariaDB usan un perfil o Testcontainers y no deben apuntar a una base real.
- El jar que genera el plugin de Spring Boot no es el artefacto de despliegue; el artefacto es `Backend/target/emporio-3.0.0.jar`.
- Si se agrega un test que necesite una dependencia nueva, se declara en `verification/pom.xml`, no en `Backend`.

## Referencias

- `verification/pom.xml`.
- `verification/src/test/java/cl/emporio/InventoryTest.java`.
- `verification/src/test/resources/application-test.properties` y `application-maria-test.properties`.
- `docs/BUILD.md`.
- `docs/ARCHITECTURE.md`, sección 2.

# 0007 · Comandos de servicio y pruebas de arquitectura

- **Estado:** aceptado
- **Fecha:** 2026-11-29
- **Decisores:** equipo de Emporio
- **Ámbito:** límites entre la web y el dominio; verificación arquitectónica

## Contexto y problema

`InventoryService` concentra las escrituras de stock —venta, recepción, traslado, ajuste, cambio de calidad y anulación— y también la administración de productos, ubicaciones, proveedores y usuarios. Para recibir los datos importa `cl.emporio.controller.Forms`, un paquete de la capa web: la dependencia va de service a controller, al revés de la regla que describe `docs/ARCHITECTURE.md`. Los `Forms` son clases mutables con anotaciones de Bean Validation y valores por defecto pensados para el binding de Thymeleaf; no son un contrato de dominio y arrastran Spring MVC al servicio.

Hoy no hay un cliente distinto de la web, pero la API REST versionada (ADR 0009), las pruebas de dominio y cualquier automatización futura necesitan invocar el servicio sin construir formularios HTML. El problema es definir un contrato de entrada estable e inmutable, sin duplicar validaciones ni agregar un framework de mapeo, y dejar una prueba que impida que la inversión de dependencias vuelva. El proyecto ya compila con Java 21 (`Backend/pom.xml`), así que los `record` están disponibles.

## Opciones consideradas

1. **Mantener `Forms` y aceptar el acoplamiento.** Es lo más barato hoy, pero impide reutilizar el servicio y hace que la capa web sea dueña de un contrato que usa el dominio. La deuda ya está documentada en la arquitectura.
2. **Mover `Forms` al paquete `service`.** Corrige el nombre del paquete, pero sigue siendo un DTO mutable de formulario con anotaciones web; el servicio pasa a depender de la forma del HTML y se pierde la validación de binding en el borde.
3. **Records inmutables definidos por el servicio y traducidos por el controlador.** El controlador conserva `Forms` y `@Valid`; un adaptador `FormCommands` convierte a `record` de `cl.emporio.service.command`; el servicio solo conoce sus comandos. Es explícito, sin librerías nuevas y con copia defensiva donde hay listas.
4. **MapStruct u otro mapeador externo.** Genera código y reduce el boilerplate, pero agrega un procesador de anotaciones y una dependencia para un mapeo lineal y pequeño.

## Factores de decisión

- Dirección de dependencias: controller → service, nunca service → controller.
- El servicio debe poder usarse desde la API y desde las pruebas sin `Forms` ni MockMvc.
- Los comandos deben ser inmutables y seguros frente a listas mutables del llamador.
- La validación de presentación (campos obligatorios, tamaños, formato) queda en el borde; las reglas de negocio, en el servicio.
- El cambio no debe alterar el comportamiento ni las plantillas existentes.
- La regla debe quedar automatizada, no solo escrita en un documento.

## Pros y contras de las opciones

| Opción | Ventajas | Costos |
| --- | --- | --- |
| Mantener `Forms` | Cero cambios | Acoplamiento service → controller y contrato web en el dominio |
| Mover `Forms` a service | Menos imports cruzados | Sigue siendo un DTO mutable con anotaciones web |
| Records + adaptador | Contrato explícito, inmutable y testeable | Más tipos y una traducción adicional |
| MapStruct | Menos mapeo manual | Dependencia y generación para un mapeo simple |

## Decisión

Se define `cl.emporio.service.command` con **records de Java 21** para cada escrito del servicio: `ProductCommand`, `LocationCommand`, `SupplierCommand`, `ReceiveLotCommand`, `TransferCommand`, `AdjustStockCommand`, `QualityChangeCommand`, `SellCommand`/`SaleLineInput`, `CancelSaleCommand`, `UserCommand` y `PasswordChangeCommand`. El actor viaja dentro del comando cuando la operación lo necesita, para que el servicio no dependa de `Authentication` ni de la sesión.

`FormCommands`, en el paquete `controller`, es el único punto que traduce `Forms` a comandos: el controlador sigue validando el binding con `@Valid` y el adaptador traduce campo a campo. `InventoryService` cambia sus firmas para recibir comandos y elimina el import de `cl.emporio.controller`. `SellCommand` copia la lista de líneas a una lista no modificable en su constructor compacto; el resto de los campos son `String`, `BigDecimal`, `LocalDate` o `Long`, ya inmutables. Los records no reemplazan las validaciones: los mensajes de negocio y las invariantes de stock siguen en el servicio, y las restricciones de forma siguen en `Forms`.

La regla se protege con **ArchUnit** en `verification`: `ArchitectureRulesTest` declara que ningún paquete `..service..` dependa de `..controller..` ni `..web..`, que `..model..` no dependa de controller, web, service ni repository, y que `..repository..` no dependa de controller ni service. La prueba importa las clases reales de `Backend/src/main/java` —el módulo de verificación ya compila esas fuentes—, de modo que una infracción falla `mvn -f verification/pom.xml verify` y no queda solo en una revisión manual. Se agrega `archunit-junit5` como dependencia de test en `verification/pom.xml`.

## Consecuencias

- **Positivas:** el servicio se puede invocar desde la API, las pruebas de dominio y futuras automatizaciones sin `Forms`; la dirección controller → service queda garantizada por una prueba; los comandos documentan la entrada de cada operación; el controlador conserva el binding y los mensajes de la web; no se duplican reglas.
- **Negativas:** más clases y una traducción manual que hay que mantener cuando cambie un formulario; el contrato de los comandos es público dentro del backend y exige disciplina de compatibilidad; ArchUnit solo comprueba dependencias de paquetes, no la semántica de los datos; un `record` con una lista sigue necesitando copia defensiva.
- **Seguimiento:** todo nuevo escrito del servicio debe nacer como comando; no volver a importar `Forms`; al agregar la API, mapear JSON → comando, no JSON → `Forms`. Si aparecen comandos con listas anidadas, revisar la copia defensiva. Mantener la prueba de arquitectura en CI y ampliarla si se agregan capas nuevas.

## Notas de implementación

- `FormCommands` no contiene reglas de negocio: solo traduce y deja pasar los valores; el servicio sigue validando.
- `SellCommand` envuelve la lista con `Collections.unmodifiableList(new ArrayList<>(items))`.
- Los comandos de usuario incluyen la contraseña en claro solo en memoria; no se registra ni se persiste.
- `ArchitectureRulesTest` usa `@AnalyzeClasses(packages = "cl.emporio", importOptions = DoNotIncludeTests.class)`.
- `CommandMappingTest` verifica que el controlador complete todos los campos y `CommandValidationTest` comprueba que el servicio rechace comandos incompletos con `BusinessException`, sin `NullPointerException`.
- Una violación de regla debe fallar el build; no se acepta una exclusión sin justificarla en el mismo commit.

## Referencias

- `Backend/src/main/java/cl/emporio/controller/FormCommands.java`.
- `Backend/src/main/java/cl/emporio/service/command/` (records y `package-info.java`).
- `Backend/src/main/java/cl/emporio/service/InventoryService.java`.
- `verification/src/test/java/cl/emporio/ArchitectureRulesTest.java`, `CommandValidationTest.java` y `web/CommandMappingTest.java`.
- `verification/pom.xml` (`archunit-junit5`).
- `docs/ARCHITECTURE.md`, sección 5.

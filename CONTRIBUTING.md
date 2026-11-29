# Contribuir a Emporio

Emporio es el sistema de ventas, inventario y bodega del Emporio Frutos Secos y Quesos / Comercializadora Ángel (Ovalle). Las contribuciones deben conservar las reglas de negocio del inventario y dejar evidencia de que siguen funcionando. Este documento explica cómo preparar el entorno, ejecutar las verificaciones y proponer un cambio.

## Antes de empezar

- Lee [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) para entender el dominio y las capas.
- Revisa el [modelo de datos](docs/MODELO-DE-DATOS.md) si vas a tocar el esquema.
- Para una regla nueva, revisa los [ADR](docs/adr/) y decide si la decisión merece uno propio.
- No incluyas credenciales, bases de datos privadas, respaldos, archivos de configuración local ni datos de personas reales. Usa datos ficticios.

## Requisitos

- JDK 21 o superior.
- Docker Desktop si vas a usar la vía de contenedores o las pruebas de integración con MariaDB.
- Git.
- No hace falta instalar Maven: el repositorio incluye el Maven Wrapper (`mvnw` y `mvnw.cmd`).

## Puesta en marcha

### Con Docker

```powershell
docker compose up --build
```

La aplicación queda en <http://127.0.0.1:8080>. Copia `.env.example` a `.env` si necesitas cambiar el puerto, las claves o el volumen; no subas `.env` al repositorio. Los detalles están en [`docs/DESPLIEGUE.md`](docs/DESPLIEGUE.md).

### Manual

1. Crea una base `emporio` en MariaDB con codificación `utf8mb4` y un usuario con permisos sobre ella.
2. Compila el backend:

   ```powershell
   .\mvnw.cmd -B -f Backend/pom.xml clean package
   ```

3. Configura la conexión y la clave inicial del administrador:

   ```powershell
   $env:DB_URL = 'jdbc:mariadb://127.0.0.1:3306/emporio'
   $env:DB_USER = 'emporio_app'
   $env:DB_PASSWORD = 'tu_clave_local'
   $env:ADMIN_PASSWORD = 'una_clave_de_12_o_mas_caracteres'
   java -jar Backend/target/emporio-1.0.0.jar
   ```

Flyway crea el esquema al arrancar y Hibernate lo valida. `ADMIN_PASSWORD` solo se usa si la tabla de usuarios está vacía; no cambia la clave de un administrador existente. El usuario inicial es `admin` salvo que definas `ADMIN_USERNAME`.

En Linux o macOS usa `./mvnw` y `export`. No publiques el backend en una interfaz distinta de `127.0.0.1` sin un proxy inverso con TLS y una revisión de seguridad.

## Build y pruebas

| Objetivo | Comando |
| --- | --- |
| Compilar el jar | `.\mvnw.cmd -B -f Backend/pom.xml clean package` |
| Pruebas rápidas (H2) | `.\mvnw.cmd -f verification/pom.xml test` |
| Verificación completa con cobertura | `.\mvnw.cmd -f verification/pom.xml verify` |
| Pruebas contra una MariaDB de pruebas | `.\mvnw.cmd -f verification/pom.xml test -Dtest.profile=maria-test` |
| Pruebas de integración con Testcontainers | `.\mvnw.cmd -f verification/pom.xml test -Dgroups=mariadb-it -DexcludedGroups=` |

Las pruebas rápidas no necesitan Docker ni MariaDB. La suite contra MariaDB vacía tablas de inventario: usa una base **exclusiva de pruebas**, nunca la instalación del negocio. Las pruebas de Testcontainers levantan su propio contenedor y tampoco tocan datos locales. El reporte de cobertura se escribe en `verification/target/site/jacoco/index.html`.

Antes de abrir un PR deben pasar, como mínimo:

```powershell
.\mvnw.cmd -B -ntp -f Backend/pom.xml clean package
.\mvnw.cmd -B -ntp -f verification/pom.xml verify
```

Si cambiaste el esquema o la configuración de MariaDB, agrega también la corrida del perfil `maria-test` o de las pruebas de integración y pega el resultado.

## Cómo agregar una regla de negocio

Las reglas de stock viven en `InventoryService`; no en los controladores ni en las plantillas. El procedimiento es:

1. **Define la invariante y el mensaje.** Escribe en español qué debe cumplirse y qué error ve la persona. Los mensajes de negocio son parte del comportamiento, no un detalle.
2. **Valida antes de mutar.** Usa `BusinessException` para los rechazos esperables y haz la comprobación antes de guardar o descontar. Una excepción debe revertir la transacción completa.
3. **Si toca stock, bloquea el producto.** Pasa por `lockProduct` y respeta el orden ascendente de ids cuando haya varios productos. No escribas `Lot.quantity` desde un controlador ni desde un repositorio.
4. **Deja el movimiento.** Cada cambio de cantidad o calidad debe crear un `Movement` con actor, motivo, tipo y venta (si corresponde). Si la regla no cambia stock, no inventes un movimiento.
5. **Agrega la prueba en `verification`.** La prueba debe fallar antes del cambio y pasar después. Cubre el camino feliz y el rechazo. Si la regla afecta una ruta, agrega una prueba MockMvc en `verification/src/test/java/cl/emporio/web/`.
6. **Actualiza la documentación.** Si cambia el modelo, agrega una migración `V2__...sql` (nunca edites `V1`) y actualiza el diccionario. Si cambia una decisión de arquitectura, escribe o actualiza un ADR. Si cambia el dominio visible, revisa el README.
7. **Ejecuta las verificaciones.** No dejes una regla sin prueba aunque el cambio parezca pequeño.

Reglas que no se negocian:

- No modificar `Backend/src/main/resources/db/migration/V1__inventario.sql` una vez publicado.
- No agregar dependencias nuevas sin justificarlo; el build lo administra el equipo de base.
- No usar `double` para dinero ni cantidades: `BigDecimal`.
- No usar la fecha del sistema directamente en reglas de negocio; usa `BusinessClock`.
- No guardar contraseñas en claro ni permitir que un usuario `VENTAS` ejecute rutas de administración.
- No romper la trazabilidad de lotes, la anulación ni la suma de subtotales.

## Convención de commits

Se usa **Conventional Commits en español**, con un tipo, un ámbito opcional y un resumen en imperativo. Ejemplos:

```text
feat(ventas): repartir una venta entre lotes por FEFO
fix(bodega): rechazar traslados al mismo destino
test(dominio): cubrir anulación doble y reposición exacta
docs(adr): documentar el bloqueo pesimista por producto
build(maven): actualizar el wrapper a Java 21
chore(ci): ejecutar la suite contra MariaDB
```

Un commit debe contener un cambio lógico y compilar. No mezcles formato, refactor y cambio de comportamiento en el mismo commit. No incluyas en el mensaje datos personales, credenciales ni números de instalación.

## Checklist de PR

- [ ] El cambio compila con `Backend/pom.xml clean package`.
- [ ] `verification/pom.xml verify` termina en `BUILD SUCCESS`.
- [ ] Las reglas nuevas tienen prueba de dominio y, si aplica, prueba web.
- [ ] No se modificó `V1__inventario.sql`; si hubo cambio de esquema, existe una migración nueva y se probó contra MariaDB.
- [ ] No hay credenciales, `.env`, respaldos, logs ni datos reales en el diff.
- [ ] Los mensajes de negocio y los comentarios están en español y son claros.
- [ ] Si cambió el comportamiento visible, se actualizaron README o documentación.
- [ ] Si se tomó una decisión de arquitectura, hay un ADR o se actualizó el existente.
- [ ] Los enlaces relativos de la documentación apuntan a archivos que existen.
- [ ] Si el cambio es visual, se adjuntó una captura real; no se agregaron capturas inventadas a `docs/`.
- [ ] El PR explica el problema, la solución y cómo se verificó.

## Estilo y revisión

- Español para documentación, mensajes de negocio y comentarios; UTF-8.
- Nombres de clases y métodos en el estilo existente; las entidades usan campos públicos y el servicio concentra la lógica.
- Prefiere cambios pequeños y revisables. Si una regla necesita tocar modelos, servicios, plantillas y migraciones, divide el trabajo por pasos verificables.
- En la revisión se prioriza: corrección del dominio, atomicidad, auditoría, autorización y pruebas. El estilo no reemplaza una prueba que falta.
- Si encuentras una discrepancia entre el código y la documentación, no la ocultes: corrígela en el mismo PR o repórtala con archivo y línea.

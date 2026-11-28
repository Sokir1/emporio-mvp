# 0001 · Spring Boot con Thymeleaf

- **Estado:** aceptado
- **Fecha:** 2026-11-28
- **Decisores:** equipo de Emporio
- **Ámbito:** arquitectura de la aplicación web

## Contexto y problema

Emporio es una aplicación de gestión para un negocio pequeño: ventas, inventario, bodega, catálogo y usuarios. La usan personas con tareas operativas, desde un navegador o desde la aplicación de escritorio, y no existen clientes móviles ni integraciones que consuman una API. La instalación es un único backend Spring Boot con una base MariaDB.

El problema es elegir una forma de interfaz que permita validar formularios, aplicar reglas de negocio en el servidor, proteger las operaciones con sesión y CSRF, y reutilizar la misma interfaz en la ventana WebView2 del escritorio sin mantener dos productos. También importa que el despliegue siga siendo un jar y que el equipo pueda entender el flujo completo sin una cadena de herramientas de frontend.

## Opciones consideradas

1. **Spring MVC con Thymeleaf y renderizado en servidor.** El controlador devuelve el nombre de una plantilla, el modelo se arma en Java y el HTML se genera en el servidor. Los formularios son `POST` clásicos y las respuestas son redirecciones.
2. **SPA con React o Vue y una API REST.** Requiere separar el contrato HTTP, agregar autenticación por token o sesión, duplicar validaciones y mantener un segundo proyecto de build.
3. **JSF u otro framework de componentes.** Resuelve el estado de la vista en el servidor, pero agrega un ciclo de vida y un modelo mental distintos a Spring MVC, sin una ventaja clara para este tamaño.
4. **HTML estático más llamadas `fetch`.** Deja toda la lógica de presentación en JavaScript y complica la protección CSRF y el renderizado inicial.

## Factores de decisión

- Tamaño del equipo y tiempo disponible para mantener dos productos.
- Necesidad de reutilizar la interfaz en la ventana WebView2 del escritorio.
- Protección de formularios con sesión, CSRF y validación del servidor.
- Simplicidad de despliegue: un jar, una base y variables de entorno.
- Costo futuro de exponer una API si aparece un cliente móvil.

## Pros y contras de las opciones

| Opción | Ventajas | Costos |
| --- | --- | --- |
| Thymeleaf | Menos piezas, CSRF y sesión integrados, reutilización directa en WebView2 | Acoplamiento UI-backend y recarga completa |
| SPA + REST | Interfaces más ricas y contrato explícito | Dos builds, autenticación por token y validaciones duplicadas |
| JSF | Estado de vista en servidor | Ciclo de vida distinto y menos conocido por el equipo |

## Decisión

Se usa **Spring Boot 3.5 con Spring MVC y Thymeleaf**. Las vistas viven en `Frontend/templates`, se comparten con un layout y fragmentos de Thymeleaf, y el backend las incluye como recursos del jar. No hay una API REST pública: las rutas devuelven HTML o redirecciones. Spring Security protege las rutas, el formulario de login y el CSRF; Thymeleaf integra el token en los formularios y muestra u oculta acciones según el rol con `sec:authorize`.

La misma web se abre desde el navegador y desde la aplicación de escritorio. La app de escritorio no tiene una capa de presentación propia: es un contenedor WebView2 sobre la URL local (ver ADR 0005).

## Consecuencias

- **Positivas:** un solo proyecto y un solo despliegue; el flujo formulario → validación → transacción → redirección es fácil de seguir; CSRF, sesión y roles se resuelven en el servidor; el escritorio reutiliza el 100 % de las pantallas; las pruebas web usan MockMvc sin navegador.
- **Negativas:** la interfaz queda acoplada al backend y a Thymeleaf; cada interacción recarga la página; no hay un contrato de API para un futuro cliente móvil; las pruebas de HTML son más frágiles que las de un componente aislado.
- **Seguimiento:** si aparece la necesidad de una app móvil o de integraciones, habrá que extraer una API sin romper las rutas MVC actuales. Mientras tanto, no se debe agregar JavaScript de negocio que duplique reglas del servidor.

## Notas de implementación

- El layout y los fragmentos viven en `Frontend/templates`; el backend los copia al jar como recursos.
- La lógica de presentación se limita a mostrar u ocultar acciones; las reglas de negocio no se duplican en JavaScript.
- Las pruebas de las páginas usan MockMvc y comprueban códigos y contenido, no un navegador real.

## Referencias

- `Backend/pom.xml`: starters `spring-boot-starter-web`, `spring-boot-starter-thymeleaf` y `thymeleaf-extras-springsecurity6`.
- `Backend/src/main/java/cl/emporio/controller/EmporioController.java`.
- `Backend/src/main/java/cl/emporio/config/SecurityConfig.java`.
- `Frontend/templates/layout.html` y las 16 plantillas.
- `docs/ARCHITECTURE.md`, secciones 2 y 5.

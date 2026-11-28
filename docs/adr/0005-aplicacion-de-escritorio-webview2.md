# 0005 · Aplicación de escritorio WebView2

- **Estado:** aceptado
- **Fecha:** 2026-11-28
- **Decisores:** equipo de Emporio
- **Ámbito:** distribución en Windows

## Contexto y problema

El negocio trabaja en Windows y necesita una aplicación que se abra como un programa, sin pedirle a la persona que recuerde una URL ni que administre una base de datos. La web ya existe y concentra todas las pantallas y reglas. El equipo no quiere mantener dos interfaces ni una segunda lógica de negocio.

La instalación real es local: el paquete incluye Java, MariaDB, el jar de la aplicación y un script de arranque. La aplicación debe iniciar el backend, abrir la vista, permitir un respaldo y apagarse de forma ordenada. También debe evitar que la ventana navegue a sitios externos.

## Opciones consideradas

1. **Un acceso directo al navegador.** Es lo más barato, pero deja la experiencia en manos del navegador, expone la URL y no administra el arranque ni el respaldo.
2. **Electron con una copia de la UI.** Duplica el frontend y el empaquetado, y agrega un runtime grande sin reutilizar Thymeleaf.
3. **Reescribir la interfaz en WinForms nativo.** Duplica pantallas y reglas, y obliga a mantener dos productos.
4. **Un host WinForms con WebView2 sobre la misma web.** La ventana es un contenedor del navegador; el backend y la base siguen siendo los mismos. El lanzador arranca el servicio local con `Emporio.ps1`.

## Factores de decisión

- La persona usuaria debe abrir un programa, no administrar una URL ni una base.
- La interfaz y las reglas no se pueden duplicar entre web y escritorio.
- El equipo debe poder respaldar y apagar el sistema desde la misma ventana.
- La instalación es local, en Windows, y no depende de un servidor externo.
- La ventana no debe convertirse en un navegador libre hacia Internet.

## Pros y contras de las opciones

| Opción | Ventajas | Costos |
| --- | --- | --- |
| Acceso directo al navegador | Costo casi nulo | Sin arranque, respaldo ni control de ventana |
| Electron con copia de UI | Ecosistema conocido | Duplica frontend y runtime |
| WinForms nativo | Integración Windows | Reescribe todas las pantallas |
| WebView2 sobre la web | Reutiliza todo y controla la ventana | Dependencia de Windows y del runtime |

## Decisión

Se implementa **`Escritorio/Emporio.cs` como host WinForms + WebView2** y `Escritorio/Lanzador.cs` como abridor. El flujo es:

1. `Emporio.ps1` crea la configuración local si no existe, inicia MariaDB y Java, y deja la aplicación escuchando en `127.0.0.1`.
2. El host lee `datos/configuracion.json`, crea el entorno WebView2 y navega a `http://127.0.0.1:<puerto>/`.
3. La ventana deshabilita DevTools, menús contextuales, autocompletado, *host objects* y permisos; cancela la navegación fuera del origen local y los intentos de abrir ventanas externas.
4. El menú ofrece respaldo, recarga, abrir la web en el navegador y apagar; el respaldo usa `mariadb-dump` desde el script.

El paquete incluye las bibliotecas WebView2 con sus licencias y un instalador del runtime para la primera ejecución. La compilación del escritorio se hace con `Escritorio/Compilar.ps1` y el compilador C# de .NET Framework; no forma parte del build Maven.

## Consecuencias

- **Positivas:** una sola interfaz para web y escritorio; funcionamiento local sin depender de un servidor externo; la persona abre un `.exe` y ve la aplicación; el respaldo y el apagado quedan integrados; la navegación externa está bloqueada.
- **Negativas:** solo Windows; depende de WebView2 Runtime y del paquete portable; el código C# es un envoltorio y no se prueba en el CI Linux; el paquete es grande (Java, MariaDB, WebView2); no hay actualización automática ni firma de código; el host requiere .NET Framework para compilar.
- **Seguimiento:** documentar la estructura del paquete y las licencias; mantener el bloqueo de navegación; si se publica, evaluar firma, actualizador y una prueba de instalación limpia.

## Notas de implementación

- El host crea un mutex por ruta para evitar dos instancias de la misma instalación.
- La navegación se cancela si el destino no comparte esquema, host y puerto con la página local.
- El menú de respaldo usa el script; el apagado guarda una copia antes de detener MariaDB.
- La primera ejecución puede requerir el instalador de WebView2 incluido en el paquete.
- El código C# no se compila en CI Linux; la verificación del backend no cubre el paquete Windows.

## Referencias

- `Escritorio/Emporio.cs` (host WebView2).
- `Escritorio/Lanzador.cs` (abridores).
- `Escritorio/Emporio.ps1` (arranque, parada y respaldo).
- `Escritorio/Compilar.ps1`.
- `docs/ESCRITORIO.md`.
- `docs/ARCHITECTURE.md`, sección 2.

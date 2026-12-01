# Compilación y estructura de escritorio

El directorio `Escritorio` conserva el código y las bibliotecas del ZIP final. La aplicación usa Windows Forms y WebView2 para presentar la misma web del backend.

## Compilar

Requisitos: Windows de 64 bits, .NET Framework con compilador C# y WebView2 Runtime instalado para ejecutar la interfaz. Las bibliotecas necesarias para compilar están incluidas con sus licencias originales.

Desde la raíz del repositorio:

```powershell
./Escritorio/Compilar.ps1
```

Los resultados se escriben en `Escritorio/bin`:

- `Emporio.exe`: abridor de la aplicación.
- `Abrir pagina web.exe`: abridor de la web.
- `EmporioApp.exe` y su configuración: interfaz Windows.
- `escritorio`: bibliotecas WebView2.

## Estructura del paquete portable

```text
Emporio/
  Emporio.exe
  Abrir pagina web.exe
  Sistema/
    EmporioApp.exe
    EmporioApp.exe.config
    Emporio.jar
    Emporio.ps1
    escritorio/
    runtime/
      java/bin/java.exe
      mariadb/bin/...
```

El JAR se obtiene al compilar `Backend`. `Escritorio/Emporio.ps1` gestiona el arranque, la parada y los respaldos. La instalación genera su configuración y credenciales locales; esos archivos no se publican.

## Credenciales locales

El primer arranque crea `datos\CREDENCIALES.txt` con la dirección, la clave inicial del administrador y las credenciales de MariaDB. Se escribe **una sola vez**: los arranques siguientes no lo pisan y una copia vieja en la raíz del paquete se borra al arrancar.

El archivo queda fuera de la raíz del paquete y con una ACL que lo deja leer solo a la cuenta de Windows que instaló, más `SYSTEM` y `Administrators` (para respaldos y soporte). Si `datos\` está en un volumen FAT o exFAT, Windows no admite ACL: el arranque avisa y sigue sin restringir el archivo.

Los respaldos `respaldos\emporio-*.sql` se escriben primero en un `.tmp` que nace vacío y **ya con la ACL restringida** (tres ACE: la cuenta que instaló, `SYSTEM` y `Administrators`) antes de que `mariadb-dump` lo abra; el dump trunca ese archivo y hereda los permisos, así que deja de ser legible para otras cuentas mientras se escribe. Después se valida (código de salida del dump y tamaño mayor que cero) y recién entonces toma el nombre final; un dump fallido no deja un `.sql` de 0 bytes ni bloquea el reintento del día siguiente. Al arrancar Emporio se repasa la ACL de todos los `.sql` y `.tmp` de `respaldos\`; los `.tmp` huérfanos que dejó una interrupción se protegen en lugar de borrarse (proteger es idempotente y no compite con un dump en curso). También se puede forzar con `Emporio.ps1 -RepararPermisos`. Un archivo copiado desde otra PC conserva la ACL de origen hasta ese repaso. Si `respaldos\` está en FAT/exFAT, el arranque avisa y el respaldo se guarda igual, sin restricción de permisos.

Qué **no** protege: `datos\configuracion.json` guarda en claro la clave de administrador y las contraseñas de MariaDB, y `datos\administracion.ini` / `datos\conexion.ini` guardan las credenciales de la base; esos archivos todavía no llevan ACL. En una PC compartida con más de una cuenta de Windows la restricción de `CREDENCIALES.txt` no alcanza; aplicar la misma ACL a esos archivos queda pendiente de decidir cuántas cuentas usan Emporio.

## Restaurar un respaldo

1. Cerrá Emporio: `Emporio.ps1 -Accion Detener`.
2. Abrí la base en **una consola aparte** (esa consola queda ocupada por el servidor, no la cierres): `runtime\mariadb\bin\mariadbd.exe --defaults-file=datos\base\my.ini --bind-address=127.0.0.1 --console`.
3. Abrí una **segunda** consola de PowerShell, situate en la carpeta `Sistema\` del paquete e importá el dump ahí. El dump incluye `CREATE DATABASE`/`USE emporio` y `DROP TABLE IF EXISTS`, así que reemplaza las tablas. PowerShell no interpreta `<`, por eso la redirección se ejecuta dentro de `cmd.exe` (mantiene los bytes del archivo sin recodificar):

   ```powershell
   cmd.exe /c "runtime\mariadb\bin\mariadb.exe --defaults-extra-file=datos\administracion.ini --default-character-set=utf8mb4 < respaldos\emporio-AAAAMMDD-HHMMSS.sql"
   ```

   Revisá que el comando termine sin error antes de seguir. La consola del servidor y la de importación son distintas: no ejecutes la importación en la ventana bloqueada por `--console`.
4. Cerrá la consola de importación y después la del servidor, y volvé a abrir Emporio.

Restaurar desde otra cuenta de Windows requiere Administrador (o iniciar sesión con la cuenta que creó el archivo): la ACL deja leer solo a esa cuenta, `SYSTEM` y `Administrators`. La restauración es un procedimiento manual y no forma parte de las pruebas automatizadas del repositorio.

Este repositorio publica el código de la versión final. No redistribuye el paquete privado de entrega ni los datos de una instalación. La comprobación del backend y las pruebas de inventario no sustituyen una prueba del paquete Windows completo.

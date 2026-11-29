# Política de seguridad de Emporio

Emporio es un sistema interno de ventas, inventario y bodega para un negocio
único. Esta política describe cómo reportar vulnerabilidades, qué activos
protege el sistema y cómo desplegarlo de forma razonablemente segura.

## Alcance

Aplica al código de este repositorio: backend Spring Boot (`Backend/`), módulo de
verificación (`verification/`), interfaz Thymeleaf (`Frontend/`), aplicación de
escritorio Windows (`Escritorio/`), workflows de CI/CD y configuración Docker.

Quedan fuera del alcance el sistema operativo, la red del local, MariaDB como
producto y las dependencias de terceros; esos reportes deben dirigirse a sus
proveedores.

## Versiones soportadas

| Versión | Soporte de seguridad |
| --- | --- |
| `1.0.x` | Recibe correcciones de seguridad |
| Ramas de desarrollo y commits sin tag | Sin garantía; se corrigen sobre `main` |

## Cómo reportar una vulnerabilidad

1. **No abras un issue público.** Un reporte público expone el problema antes de
   que exista una corrección.
2. Usa el reporte privado de GitHub: [Security → Report a
   vulnerability](https://github.com/Sokir1/emporio-mvp/security/advisories/new).
3. Incluye, cuando sea posible:
   - versión o commit afectado y entorno (Docker Compose, ejecución local o
     escritorio);
   - pasos mínimos para reproducir el problema;
   - impacto esperado: lectura o alteración de datos, escalada de privilegios,
     denegación de servicio o exposición de credenciales;
   - evidencia recortada y **sin** datos reales de clientes, ventas ni claves.
4. Confirmaremos la recepción por el mismo canal y coordinaremos la corrección y
   la divulgación. No hay un SLA formal: este es un proyecto pequeño y de uso
   interno, con atención según disponibilidad.

No se aceptan pruebas que afecten datos reales del negocio, que interrumpan una
instalación en producción ni que accedan a sistemas de terceros sin permiso.

## Modelo de amenazas

### Activos a proteger

- **Datos de ventas e inventario**: ventas, líneas, lotes, vencimientos,
  movimientos, precios y stock. Son el registro comercial del negocio.
- **Credenciales de usuarios**: usuarios, hashes BCrypt, roles `ADMIN` y
  `VENTAS`, sesiones activas y tokens CSRF.
- **Credenciales de infraestructura**: claves de MariaDB, `ADMIN_PASSWORD`,
  variables de `.env`, respaldos y configuración de Docker.
- **Disponibilidad**: la caja y la bodega dependen de la web; una caída detiene
  la operación.

### Actores y superficies

- **Personal interno** con acceso legítimo pero con permisos distintos. Un
  usuario `VENTAS` no debería poder administrar usuarios, productos, entradas ni
  anular ventas.
- **Atacante en la red local o en Internet** si la instancia se publica. La
  aplicación no tiene TLS propio ni autenticación multifactor; el límite de
  intentos de login no reemplaza un rate limit del borde, así que depende del
  proxy inverso y del cortafuegos del anfitrión.
- **Equipo comprometido o compartido**: malware, sesiones abiertas o respaldos
  copiados fuera del local.
- **Dependencias y cadena de suministro**: bibliotecas Maven, imágenes Docker y
  acciones de GitHub.
- **Errores de configuración**: credenciales de desarrollo conocidas, puertos
  expuestos, base de datos accesible desde la red o respaldos sin cifrar.

### Controles existentes

- Autenticación por formulario con BCrypt (mínimo 12 caracteres para el
  administrador inicial) y sesión de servidor; cookie `HttpOnly` y
  `SameSite=Lax`; timeout de 30 minutos.
- Sesiones endurecidas: `changeSessionId()` al autenticar, máximo 1 sesión por
  usuario, logout que invalida la sesión y borra `JSESSIONID` y `XSRF-TOKEN`.
- CSRF activo para formularios, CSP restrictiva, `frame-ancestors 'self'` y
  `X-Frame-Options: SAMEORIGIN`; `Referrer-Policy`, `Permissions-Policy` y HSTS
  (solo en producción) configurados en `SecurityConfig`.
- Autorización por roles explícita en las rutas administrativas; los usuarios
  deshabilitados no pueden iniciar sesión.
- Límite de intentos de login (5 fallos en 15 minutos, bloqueo temporal
  configurable) y auditoría de seguridad en el logger `AUDIT`.
- Flyway con `ddl-auto=validate`: el esquema se versiona y no se altera solo.
- Errores sin mensajes internos ni stacktrace, con `requestId` para soporte;
  actuator solo expone `health` público y el resto exige `ADMIN`.
- Imagen Docker multi-stage que ejecuta como usuario sin privilegios.
- `.env` ignorado por Git y CI con CodeQL y Dependabot.

El detalle de amenazas, controles y pendientes está en
[docs/SEGURIDAD.md](docs/SEGURIDAD.md).

### Riesgos asumidos

- La compilación local y el compose de desarrollo usan credenciales conocidas
  para que el primer arranque sea reproducible. **No son aptas para
  producción.**
- No hay MFA ni recuperación de contraseña por correo. El límite de intentos es
  en memoria: se pierde al reiniciar y no se comparte entre instancias.
- La aplicación no termina TLS; debe publicarse detrás de un proxy con HTTPS.
- La aplicación de escritorio ejecuta el backend en `127.0.0.1`, pero la
  seguridad física del equipo queda fuera del control del sistema.
- No emite documentos fiscales ni se integra con servicios externos.

## Recomendaciones de despliegue

1. **Publicá siempre detrás de TLS** (Caddy, Nginx o Traefik) y no expongas el
   puerto de la aplicación directamente a Internet. En el compose de producción
   el puerto queda en loopback.
2. **Cambiá todas las claves por defecto**: `ADMIN_PASSWORD`,
   `MARIADB_PASSWORD` y `MARIADB_ROOT_PASSWORD`. Usá valores largos y únicos;
   guardá `.env` con permisos restringidos y fuera de Git.
3. **No expongas MariaDB** al anfitrión ni a la red. La aplicación debe ser el
   único cliente; para administrar la base usá `docker compose exec` o un túnel.
4. **Aplicá el principio de menor privilegio**: una cuenta `ADMIN` por persona,
   cuentas `VENTAS` para el mostrador y deshabilitá de inmediato a quien deje de
   operar el sistema.
5. **Respaldá y probá la restauración**: copias periódicas del volumen de
   MariaDB, cifradas en reposo y fuera del mismo equipo. Un respaldo no
   verificado no es un respaldo.
6. **Actualizá las dependencias** con los pull requests de Dependabot y reconstruí
   la imagen cuando cambie el `pom.xml`, la base o el JDK.
7. **No publiques actuator**: `health` puede ser público, pero `metrics`,
   `prometheus` e `info` deben quedar detrás de autenticación `ADMIN` y, de
   preferencia, en una red de monitoreo.
8. **Restringí el acceso a la red** con cortafuegos y, si la web sale del local,
   con VPN o lista de IPs permitidas. Mantené actualizados el sistema operativo,
   Docker y el navegador.
9. **Revisá los logs** sin datos sensibles y conservá la trazabilidad de
   movimientos y anulaciones que ya genera el dominio.

## Prácticas del repositorio

- Los cambios pasan por pull request y CI (build, verificación, cobertura,
  CodeQL y MariaDB real).
- Dependabot propone actualizaciones semanales de Maven y de acciones.
- No se aceptan claves, `.env`, respaldos ni datos reales en commits.
- Las vulnerabilidades se corrigen primero y se documentan después de que la
  actualización esté disponible.

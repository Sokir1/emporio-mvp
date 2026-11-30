# Seguridad de Emporio

Documento de referencia de los controles de seguridad de la aplicación local/LAN del
Emporio Frutos Secos y Quesos. Todo lo que se afirma aquí existe en el código de
`Backend/` y está cubierto, en la medida de lo posible, por las pruebas de
`verification/`.

## 1. Alcance y modelo de amenazas

### Qué protege la aplicación

| Activo | Por qué importa |
|---|---|
| Credenciales y sesiones | El acceso a ventas, stock y precios depende de una cuenta |
| Datos de inventario y ventas | Son la operación real del negocio: stock, lotes, precios y márgenes |
| Datos personales | Nombres y contactos de proveedores y personas del equipo en la base |
| Integridad de la operación | Una venta o un ajuste de stock mal hecho descuadra el inventario |
| Disponibilidad | Sin la app no se puede vender ni recibir mercadería |

### Supuestos

- La aplicación corre en un servidor del negocio o en una red local de confianza
  (LAN), no expuesta directamente a internet.
- Quienes usan el sistema son personas conocidas del negocio y tienen una cuenta
  individual; la aplicación no se comparte con clientes finales.
- La base MariaDB, el sistema operativo y el servidor son administrados por el
  negocio o por quien despliega; la aplicación no protege un servidor ya
  comprometido.
- La aplicación no termina TLS: en producción se espera un proxy inverso que
  termine HTTPS (ver `docs/DESPLIEGUE.md`).
- No hay MFA, recuperación de contraseña por correo ni flujo de autoservicio.

### Amenazas consideradas

| Amenaza | Escenario típico | Mitigación principal |
|---|---|---|
| Fuerza bruta de contraseñas | Alguien prueba claves desde un equipo de la LAN | Límite de intentos con bloqueo temporal |
| Fijación de sesión | Un atacante consigue que la víctima use un `JSESSIONID` conocido | `changeSessionId()` al autenticar |
| Robo de cookie de sesión | Malware o una PC compartida lee la cookie | Cookie `HttpOnly` y `SameSite=Lax` |
| CSRF | Una página externa envía un formulario en nombre del usuario | CSRF activo con token por sesión |
| XSS / inyección de contenido | Un dato malicioso llega al navegador | CSP estricta y escape de Thymeleaf |
| Clickjacking | La app se embebe en un iframe ajeno | `X-Frame-Options: SAMEORIGIN` y `frame-ancestors 'self'` |
| Abuso de roles | Un usuario `VENTAS` intenta entrar a administración | Reglas explícitas por ruta y 403 propio |
| Falta de trazabilidad | No se sabe quién intentó entrar o borrar algo | Auditoría `AUDIT` con usuario, IP y resultado |
| Contraseña inicial débil | El administrador arranca con una clave corta | `ADMIN_PASSWORD` de mínimo 12 caracteres y fallo al arrancar |
| Fuga de detalles internos | Un error 500 muestra SQL o una traza | Páginas amables, sin trazas ni SQL; requestId para soporte |

### Fuera de alcance

- Seguridad del sistema operativo, de MariaDB o de la red física.
- Ataques de denegación de servicio distribuidos.
- Un atacante con control total del servidor o de la base.
- Protección de una exposición directa a internet: ver la sección 6.

## 2. Controles aplicados

### 2.1 Autenticación y contraseñas

| Control | Dónde está | Por qué |
|---|---|---|
| Hash BCrypt | `InventoryService.createUser` / `changePassword` y `SecurityConfig.passwords()` | Nunca se guarda una contraseña en claro |
| Contraseña de usuario: mínimo 10 y máximo 72 bytes | `InventoryService` | 72 bytes es el límite técnico de BCrypt; más bytes se truncan |
| Contraseña inicial de administrador: mínimo 12, máximo 72 bytes | `Bootstrap.LONGITUD_MINIMA_ADMIN` | La cuenta con más privilegios tiene el requisito más alto |
| `ADMIN_PASSWORD` obligatoria en el primer arranque | `Bootstrap.validarCredencialesIniciales()` | La app no arranca con un administrador sin contraseña |
| El administrador inicial no se recrea ni se sobrescribe | `Bootstrap.run()` (solo actúa si `users.count()==0`) | Reiniciar el servicio no cambia la clave de una cuenta existente |
| Usuario deshabilitado no puede entrar | `UserDetailsService` (`disabled(!u.enabled)`) | Baja lógica sin borrar historial |
| Baja de usuario: nadie se da de baja a sí mismo y queda al menos un ADMIN activo | `InventoryService.toggleUser` | Evita dejar el sistema sin administración |
| La cuenta bloqueada se marca con `accountLocked` | `SecurityConfig.users(...)` | Spring Security lanza `LockedException` antes de revisar la contraseña |

### 2.2 Sesiones y cookies

| Control | Dónde está | Por qué |
|---|---|---|
| Fijación de sesión: `changeSessionId()` | `SecurityConfig` | El identificador cambia al autenticar |
| Política `IF_REQUIRED` | `SecurityConfig` | No se crea sesión para recursos públicos |
| Máximo 1 sesión por usuario | `SecurityConfig` (`maximumSessions(1)`) | Un segundo ingreso invalida el anterior; evita sesiones olvidadas |
| `SessionRegistry` + `HttpSessionEventPublisher` | `SecurityConfig` | Permite expirar sesiones concurrentes correctamente |
| Baja de usuario con sesión viva | `EmporioController` + `SesionesUsuario.expirar` | Al deshabilitar una cuenta su sesión abierta se marca vencida en el acto; no sobrevive hasta el timeout |
| Logout invalida sesión y borra cookies | `SecurityConfig` | `JSESSIONID` y `XSRF-TOKEN` no quedan en el navegador |
| Cookie `HttpOnly` y `SameSite=Lax` | `application.properties` (valores operativos) | El JavaScript no puede leer `JSESSIONID`; se evita el envío cross-site |
| Timeout de sesión de 30 minutos | `application.properties` | Reduce la ventana de una sesión olvidada |

### 2.3 CSRF

El CSRF **está activo** y se mantiene en todas las rutas con sesión. La configuración
vive en `SecurityConfig.security(...)`:

- `CookieCsrfTokenRepository.withHttpOnlyFalse()`: el token se guarda en la cookie
  `XSRF-TOKEN` (con `SameSite=Lax`) y es legible por JavaScript (necesario si el
  frontend hace POST por `fetch`). La cookie no es `HttpOnly` a propósito; la de
  sesión sí.
- `CsrfTokenRequestAttributeHandler` con nombre `_csrf`: entrega el token sin
  enmascarar en el atributo de petición `_csrf`.
- `csrf(...)` queda habilitado por defecto; no hay rutas con CSRF desactivado en la
  cadena principal.

Cómo se envía hoy:

1. **Formularios Thymeleaf**: usan `th:action="@{...}"`; el
   `CsrfRequestDataValueProcessor` de Spring Security agrega automáticamente
   `<input type="hidden" name="_csrf" ...>` en cada POST. Es el camino que usan
   login, ventas, bodega, usuarios y “Mi cuenta”.
2. **JavaScript**: puede leer la cookie `XSRF-TOKEN` y enviar el valor en la cabecera
   `X-XSRF-TOKEN`, o publicar el atributo `_csrf` como
   `<meta name="_csrf" content="...">` (el atributo está disponible en cada
   petición). Hoy `app.js` no hace POST por `fetch`; la preparación existe para cuando
   se agregue. La plantilla `layout.html` no se modifica en esta tarea.

La cookie `SameSite=Lax` es una segunda barrera, pero no reemplaza al token: se
mantiene el control del lado del servidor.

### 2.4 Cabeceras de seguridad

| Cabecera | Valor / configuración | Dónde |
|---|---|---|
| `Content-Security-Policy` | `default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; font-src 'self'; connect-src 'self'; object-src 'none'; base-uri 'self'; form-action 'self'; frame-ancestors 'self'` | `SecurityConfig.CSP` |
| `X-Frame-Options` | `SAMEORIGIN` | `SecurityConfig` |
| `Referrer-Policy` | `no-referrer` | `SecurityConfig` |
| `Permissions-Policy` | cámara, micrófono, geolocalización, pagos y USB deshabilitados; ajustable por property | `SecurityConfig` |
| `Strict-Transport-Security` | Solo con perfil `prod` o `emporio.security.hsts.habilitado=true`; `includeSubDomains` configurable | `SecurityConfig` |
| `X-Content-Type-Options`, `X-XSS-Protection`, cache | Valores por defecto de Spring Security | `SecurityConfig` |

La CSP es deliberadamente estricta: las plantillas propias no usan CDNs, estilos
inline ni scripts inline, así que `'self'` alcanza. `frame-ancestors 'self'` y
`SAMEORIGIN` son coherentes. HSTS no se anuncia en HTTP local porque el escritorio
WebView2 y el arranque de desarrollo no usan TLS; activarlo allí rompería el acceso.

### 2.5 Autorización por ruta

Las reglas están en `SecurityConfig` (método `security`). Lo público es solo:
`/assets/**`, `/login`, `/login/bloqueado`, `/error` y `/favicon.ico`.

| Ruta | Método | Quién |
|---|---|---|
| `/productos/nuevo`, `/productos/*/editar` | GET | ADMIN |
| `/productos/**` | POST | ADMIN (incluye alta, edición y cambio de estado) |
| `/entradas/nueva`, `/entradas/**` | GET/POST | ADMIN |
| `/bodega/**` | POST | ADMIN (traslado, ajuste y calidad) |
| `/ubicaciones/**`, `/proveedores/**`, `/usuarios/**` | GET/POST | ADMIN |
| `/ventas/*/anular` | POST | ADMIN |
| `/reportes/**` (incluye `/reportes/inventario.csv`, `/reportes/ejecutivo` y su CSV) | GET | ADMIN |
| Resumen, productos, bodega, ventas, alertas, movimientos, “Mi cuenta” | GET/POST | Cualquier usuario autenticado |
| `/api/v1/**` (salvo conciliación) | GET/POST | Cualquier usuario autenticado; 401/403 JSON |
| `/api/v1/reconciliation` | GET | ADMIN |
| `/v3/api-docs`, `/swagger-ui/**` | GET | Sesión iniciada, con CSP que permite los estilos de Swagger |
| `/actuator/**` | * | Cadena aparte: `health` y probes públicos (solo `status`); `info`, `metrics` y `prometheus`, ADMIN por HTTP Basic |

Respuestas de error:

- 403 con la página propia `seguridad.html` y estado HTTP real 403
  (`AccesoDenegadoHandler` + `PaginaSeguridad`).
- 401 JSON para clientes que envían `Accept: application/json`
  (`PuntoEntradaAutenticacion` y `AccesoDenegadoHandler`).
- 302 a `/login` para un navegador sin sesión.

### 2.6 Límite de intentos de login

Implementado en `security/LoginAttemptService` y `security/LoginBloqueoFiltro` sin
dependencias nuevas:

- Mapa `ConcurrentHashMap` clave `usuario` + `IP`, con ventana deslizante.
- Por defecto: máximo **5 fallos en 15 minutos**; el par queda bloqueado **15
  minutos**.
- El bloqueo es por **par usuario/IP**: cinco fallos desde otra máquina no impiden
  que el dueño entre con su clave desde la suya. `exito()` borra solo el par que
  acertó; los bloqueos de las demás IPs se conservan.
- El bloqueo por **cuenta** se conserva, pero exige pares bloqueados de **al menos
  3 IPs distintas** (`estaBloqueadoUsuario`). Con una o dos IPs castigadas la
  cuenta sigue abierta desde un origen nuevo; a partir de tres el patrón ya es
  distribuido y el `UserDetailsService` marca la cuenta como bloqueada.
- `LoginBloqueoFiltro` se ejecuta antes de `UsernamePasswordAuthenticationFilter`:
  si el `POST /login` viene de un par bloqueado, no autentica, audita
  `loginBloqueado` y redirige a `/login/bloqueado?minutos=N` con el mismo handler.
- **Residual:** con 1 o 2 IPs bloqueadas, quien tenga la clave correcta todavía
  puede entrar desde una IP nueva; y un atacante con al menos 3 IPs puede forzar el
  bloqueo de la cuenta hasta que expire la ventana. La IP sale de `getRemoteAddr()`
  (no se confía en `X-Forwarded-For`); el default es loopback
  (`server.address=127.0.0.1` y `APP_BIND=127.0.0.1` en Compose) y publicar en
  `0.0.0.0` es opt-in detrás de un proxy de confianza.
- Limpieza periódica (`@Scheduled`, cada 5 minutos) y tope duro de 10.000 registros
  para que un flujo de usuarios inexistentes no haga crecer el mapa sin límite.
- El mensaje de bloqueo es claro y no revela si la contraseña era correcta:
  `/login/bloqueado?minutos=N` con la plantilla `seguridad.html`.

Propiedades (todas con default; se pueden pasar por entorno):

| Propiedad | Default | Uso |
|---|---|---|
| `emporio.security.login.max-intentos` | `5` | Fallos permitidos antes de bloquear |
| `emporio.security.login.ventana` | `PT15M` | Ventana deslizante (ISO-8601) |
| `emporio.security.login.bloqueo` | `PT15M` | Duración del bloqueo |
| `emporio.security.login.limpieza-ms` | `300000` | Intervalo de limpieza |

**Limitación conocida:** los intentos viven en memoria del proceso. Si la app se
reinicia, los bloqueos se pierden; y si se ejecutan varias instancias, cada una
lleva su propio contador. Para producción con más de una instancia, ver la sección
6.

### 2.7 Auditoría de seguridad

`security/AuditoriaSeguridad` escribe una línea por evento con el logger dedicado
`AUDIT`. Formato estable, pensado para que cualquier colector lo parsee sin
dependencias:

```text
ts=<ISO-8601> evento=<LOGIN_OK|LOGIN_FALLIDO|LOGIN_BLOQUEADO|BLOQUEO|LOGOUT|CAMBIO_CLAVE|USUARIO_CREADO|ACCESO_DENEGADO> usuario="..." actor="..." ip="..." resultado=... requestId="..." detalle="..."
```

| Evento | Cuándo | Origen |
|---|---|---|
| `LOGIN_OK` | Login correcto | `AutenticacionExitosaHandler` |
| `LOGIN_FALLIDO` | Credenciales inválidas, cuenta deshabilitada | `AutenticacionFallidaHandler` |
| `LOGIN_BLOQUEADO` | Intento con la cuenta ya bloqueada | `AutenticacionFallidaHandler` |
| `BLOQUEO` | El intento alcanzó el umbral | `AutenticacionFallidaHandler` + `LoginAttemptService` |
| `LOGOUT` | Logout explícito | `SecurityConfig` (logout handler) |
| `CAMBIO_CLAVE` | Cambio de contraseña propio | `AuditoriaWebInterceptor` |
| `USUARIO_CREADO` | Alta de usuario | `AuditoriaWebInterceptor` y `Bootstrap` |
| `ACCESO_DENEGADO` | 403 / 401 JSON | `AccesoDenegadoHandler` |

El intento que alcanza el umbral se registra primero como `LOGIN_FALLIDO` y después
como `BLOQUEO`; los intentos posteriores con la cuenta bloqueada son
`LOGIN_BLOQUEADO` y no se vuelven a contar.

Reglas del formato: nunca se registra contraseña, hash ni token; los valores se
recortan y se escapan saltos de línea y comillas para que un dato no inyecte campos
falsos. La IP es `request.getRemoteAddr()` directa; a propósito **no** se confía en
`X-Forwarded-For` (ver sección 6). El `requestId` viene de `CorrelationIdFilter` y
también se devuelve en la cabecera `X-Request-Id` y en los mensajes de error.

### 2.8 Bootstrap del administrador

`config/Bootstrap`:

1. Si `app_users` ya tiene filas, no hace nada: no recrea ni sobrescribe.
2. Si está vacía, exige `emporio.admin.password` (mapeada a `ADMIN_PASSWORD`) con
   mínimo 12 caracteres, máximo 72 bytes y un usuario válido
   (`[a-zA-Z0-9._-]{1,80}`). Si falta o no cumple, lanza `IllegalStateException` con
   un mensaje claro y la aplicación **no arranca**.
3. Crea el usuario `ADMIN` con el nombre configurado (`emporio.admin.username`, por
   defecto `admin`), registra la creación sin la contraseña e indica cambiarla en
   el primer ingreso.
4. Deja el evento `USUARIO_CREADO` en la auditoría.

### 2.9 Errores y correlación

- `controller/WebAdvice` devuelve mensajes amables para errores de negocio,
  conflictos de datos y errores HTTP con estado (404, 405, 403, etc.), con la
  referencia del `requestId` cuando existe. No muestra trazas ni detalles de SQL.
- Los errores no previstos (500) los registra `cl.emporio.web.ErrorLoggingAdvice`,
  de la tarea de observabilidad, con el mismo `requestId` y sin exponer la traza al
  usuario. `WebAdvice` no duplica ese manejador.
- `CorrelationIdFilter` asigna `X-Request-Id` (de 8 a 64 caracteres seguros) y lo
  pone en el MDC; `IdentificadorPeticion` lo toma para la auditoría y las páginas de
  error.

## 3. Configuración operativa

Las propiedades de seguridad tienen defaults en el código y se pueden sobrescribir
por entorno (Spring Boot aplica el relaxed binding: mayúsculas y guiones bajos). No
es necesario editar `application.properties`:

| Variable de entorno | Propiedad | Default |
|---|---|---|
| `EMPORIO_SECURITY_SESIONES_MAXIMAS` | `emporio.security.sesiones-maximas` | `1` |
| `EMPORIO_SECURITY_LOGIN_MAX_INTENTOS` | `emporio.security.login.max-intentos` | `5` |
| `EMPORIO_SECURITY_LOGIN_VENTANA` | `emporio.security.login.ventana` | `PT15M` |
| `EMPORIO_SECURITY_LOGIN_BLOQUEO` | `emporio.security.login.bloqueo` | `PT15M` |
| `EMPORIO_SECURITY_HSTS_HABILITADO` | `emporio.security.hsts.habilitado` | `false` |
| `EMPORIO_SECURITY_HSTS_INCLUIR_SUBDOMINIOS` | `emporio.security.hsts.incluir-subdominios` | `true` |
| `EMPORIO_SECURITY_HSTS_MAX_EDAD_SEGUNDOS` | `emporio.security.hsts.max-edad-segundos` | `31536000` |
| `EMPORIO_SECURITY_PERMISSIONS_POLICY` | `emporio.security.permissions-policy` | cámara, micrófono, geolocalización, pagos y USB deshabilitados |

En el perfil `prod` (o con `EMPORIO_SECURITY_HSTS_HABILITADO=true`) se agrega
`Strict-Transport-Security`. Para que la auditoría salga en un archivo o colector
aparte, se puede definir un logger `AUDIT` en la configuración de logging del
despliegue (por ejemplo, `logging.level.AUDIT=INFO` ya es el default porque el
logger hereda el nivel raíz).

## 4. Rotación de credenciales

### Contraseña del administrador inicial

1. `ADMIN_PASSWORD` **solo se lee al crear el primer administrador**. Cambiarla en
   el `.env` de un volumen ya inicializado no cambia la clave de la base.
2. Para rotarla con la app funcionando: ingresar como administrador → **Mi cuenta**
   → cambiar la contraseña. El cambio queda auditado como `CAMBIO_CLAVE` y la
   sesión actual se invalida.
3. Si se perdió la única cuenta ADMIN: no hay recuperación automática. Restaurar
   un respaldo, o insertar un hash BCrypt nuevo en `app_users.password_hash` con un
   procedimiento controlado y acceso de administrador a la base. Nunca guardar la
   contraseña en claro en el repositorio ni en los logs.

### Contraseñas de usuarios

- Cada persona cambia la suya desde **Mi cuenta** (`/mi-cuenta/clave`).
- Quien administra crea las cuentas desde `/usuarios`; la contraseña se define al
  crear y debe tener entre 10 y 72 bytes.
- Desde `/usuarios` también se da de baja y se reactiva una cuenta. La baja exige
  que no sea la propia cuenta ni el último `ADMIN` activo, y cierra en el acto la
  sesión abierta de esa persona; la reactivación vuelve a habilitar el login.

### Credenciales de infraestructura

- `DB_PASSWORD`, `MARIADB_PASSWORD` y `MARIADB_ROOT_PASSWORD` viven en el entorno o
  en el `.env` del despliegue, nunca en el repositorio.
- `ADMIN_PASSWORD` debe ser distinta de las credenciales de la base y rotarse si se
  sospecha exposición.
- Al cambiar una contraseña en la base, reiniciar la app (Hikari mantiene el pool) y
  verificar `/actuator/health`.

## 5. Cómo verificar los controles

```powershell
# Las pruebas de seguridad y las de dominio, con base H2
.\mvnw.cmd -B -ntp -f verification/pom.xml clean verify
```

La clase `verification/src/test/java/cl/emporio/SecurityTest.java` comprueba:

- cabeceras CSP, `X-Frame-Options`, `Referrer-Policy`, `Permissions-Policy` y
  ausencia de HSTS fuera de producción;
- cookie `XSRF-TOKEN` legible y atributo `_csrf` presente;
- 302 al login sin sesión; 403 propio para un usuario `VENTAS`; 401 JSON para
  `Accept: application/json`;
- bloqueo tras los intentos configurados, mensaje claro y limpieza al ingresar;
- página 404 amable con referencia de soporte.

La clase `verification/src/test/java/cl/emporio/web/AutorizacionTest.java` audita
la autorización de todas las rutas:

- declara en una tabla el rol esperado de cada `@RequestMapping` de
  `EmporioController`, `ReportesController`, `PaginaLoginBloqueadoController` y
  `ApiInventoryController`; la prueba de reflexión falla si aparece una ruta nueva
  sin declarar (o si se elimina una existente);
- audita además las rutas de infraestructura que no son `@RequestMapping`:
  `/v3/api-docs`, `/swagger-ui/**` y los endpoints de actuator; ninguna puede
  devolver 200 a un anónimo salvo `health`, que es público a propósito;
- comprueba que `VENTAS` recibe 403 con la página propia en todas las rutas ADMIN,
  incluidas `/reportes/inventario.csv` y `/reportes/ejecutivo/**`, y JSON 403 en
  `/api/v1/reconciliation`;
- comprueba que `ADMIN` abre las pantallas de administración —incluido el reporte
  ejecutivo— y completa las acciones sensibles (alta/edición, entradas, bodega,
  catálogos, usuarios, anulación y exportación);
- comprueba que toda ruta no pública redirige al login sin sesión, y que la API
  responde 401 JSON en lugar de redirigir.

Con la aplicación levantada:

```bash
# Cabeceras
curl -s -D - -o /dev/null http://127.0.0.1:8080/login
# /productos sin sesión debe ser 302 a /login
curl -s -o /dev/null -w "%{http_code} %{redirect_url}\n" http://127.0.0.1:8080/productos
```

Para el bloqueo de login, el navegador envía el token CSRF del formulario; hacerlo
con `curl` requiere primero obtener la cookie y el `_csrf` del HTML de `/login`. El
flujo completo está probado en `SecurityTest`.

## 6. Qué falta para exponer la aplicación a internet

La aplicación está pensada para LAN. Antes de publicarla en internet, como mínimo:

1. **TLS de extremo a extremo** en un proxy inverso (nginx, Caddy, Traefik) con
   certificados válidos y HSTS activo (`SPRING_PROFILES_ACTIVE=prod` o
   `EMPORIO_SECURITY_HSTS_HABILITADO=true`). No publicar el puerto HTTP de la app.
2. **Cookies `Secure`** además de `HttpOnly` y `SameSite` (requiere HTTPS).
3. **Proxy de confianza y `server.forward-headers-strategy=framework`** para que la
   IP sea la del cliente y no la del proxy; si no, el límite por IP pierde sentido.
   La aplicación hoy usa `getRemoteAddr()` a propósito.
4. **Límite de intentos persistente** (base o Redis) para sobrevivir reinicios y
   funcionar con varias instancias; hoy es en memoria.
5. **Segundo factor** para ADMIN (TOTP) y un flujo de recuperación de contraseña.
6. **MFA/CAPTCHA o rate limiting en el borde** para la fuerza bruta distribuida.
7. **Auditoría centralizada** (SIEM/colector) con alertas por `LOGIN_FALLIDO`,
   `BLOQUEO` y `ACCESO_DENEGADO`; hoy el logger `AUDIT` escribe en el log estándar.
8. **Sesiones en almacén compartido** si hay más de una instancia.
9. **CSP con nonces o hashes** si se agregan scripts inline; hoy no hay.
10. **Escaneo de dependencias y análisis estático** en CI, más una revisión de
    configuración de MariaDB (usuarios, privilegios mínimos, copias cifradas).
11. **Cabecera `Secure` + HSTS probados** y una prueba de penetración externa.
12. **Separación de redes**: la base no debe ser accesible desde internet; la app
    tampoco debería aceptar conexiones directas fuera del proxy.

Mientras no se cumplan estos puntos, la recomendación es mantener la aplicación
escuchando en `127.0.0.1` o en la LAN y no exponerla directamente.

## 7. Referencias

- `Backend/src/main/java/cl/emporio/config/SecurityConfig.java`
- `Backend/src/main/java/cl/emporio/config/Bootstrap.java`
- `Backend/src/main/java/cl/emporio/controller/WebAdvice.java`
- `Backend/src/main/java/cl/emporio/security/`
- `Frontend/templates/seguridad.html`
- `verification/src/test/java/cl/emporio/SecurityTest.java`
- `verification/src/test/java/cl/emporio/web/AutorizacionTest.java`
- `docs/OPERACION.md` (actuator, request-id y logs)
- `docs/DESPLIEGUE.md` (TLS, Docker y rotación)

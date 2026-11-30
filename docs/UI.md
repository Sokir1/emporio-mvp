# Sistema de diseño y accesibilidad · Emporio

Este documento describe el sistema visual que vive en `Frontend/static/assets/app.css`
y las interacciones de `Frontend/static/assets/app.js`. No hay framework, CDN ni paso de
build: son HTML, CSS y JavaScript vanilla servidos por Spring Boot + Thymeleaf.

## 1. Principios

1. **Legible antes que decorativo.** Todo el texto visible está en español y usa una
   escala común. Los datos usan números tabulares para que las tablas se lean en columna.
2. **Un solo camino para cada patrón.** Botones, campos, alertas, tablas y vacíos usan
   las clases documentadas aquí; si una pantalla necesita algo nuevo, se agrega como
   variante y no como estilo suelto.
3. **Accesible por defecto.** Foco visible, etiquetas, contrastes AA, regiones vivas y
   confirmaciones con `<dialog>` forman parte del componente, no de un parche posterior.
4. **Compatible con el backend.** Los `id`, `name` y clases que ya existían se conservan:
   otras pruebas y el servidor dependen de ellos. Ver §8.

## 2. Tokens

Todos los valores viven en `:root` (y se sobrescriben en el bloque
`@media (prefers-color-scheme: dark)`). Un componente nuevo debe usar estos tokens en
lugar de colores o medidas sueltas.

### 2.1 Color y superficies

| Token | Claro | Oscuro | Uso |
| --- | --- | --- | --- |
| `--brand-950` | `#14261b` | `#14261b` | Fondo del sidebar y del login |
| `--brand-800` | `#244531` | `#c4e0b6` | Texto de enlace oscuro / acentos |
| `--brand-700` | `#2e5940` | `#a8cc9b` | Enlaces de texto y botones ghost |
| `--brand-50` | `#f2f7ee` | `#1c2a21` | Fondo suave de iconos y hover |
| `--lime` | `#d7e9bd` | `#d7e9bd` | Navegación activa y selección |
| `--surface-page` | `#f6f7f2` | `#101711` | Fondo general |
| `--surface` | `#ffffff` | `#18221b` | Tarjetas, tablas y diálogos |
| `--surface-alt` | `#fafbf7` | `#1e2a21` | Cabeceras de tabla y notas |
| `--border` | `#dfe4d8` | `#2c3a2f` | Bordes de tarjetas y separadores |
| `--text` | `#1f2a23` | `#e8eee6` | Texto principal |
| `--text-muted` | `#5b665e` | `#b9c6bc` | Texto secundario |
| `--text-subtle` | `#69746b` | `#a7b4aa` | Pie de página y placeholders |
| `--action-primary-bg` | `#2f5a3c` | `#9fcb85` | Botón primario |
| `--action-danger-bg` | `#9b2f2a` | `#b3413b` | Botón de peligro |
| `--focus-ring` | `#1f5a34` | `#f0cf8a` | Foco visible |

Los estados (éxito, error, advertencia, información y violeta) tienen su propio par
`--*-text` / `--*-bg` / `--*-border` para que el mismo componente funcione en claro y
oscuro. No se usan colores de estado sueltos.

### 2.2 Tipografía y escala

Fuente: `"Segoe UI", system-ui, -apple-system, "Helvetica Neue", Arial, sans-serif`.
La historia del login usa `Georgia, "Times New Roman", serif` como acento editorial.

| Token | Rango | Uso |
| --- | --- | --- |
| `--fs-14` | 14–15 px con `clamp()` | Texto auxiliar, etiquetas, tablas |
| `--fs-16` | 16–17 px con `clamp()` | Texto base y campos |
| `--fs-20` | 20–24 px con `clamp()` | `h3`, títulos de tarjeta |
| `--fs-24` | 24–30 px con `clamp()` | `h2` de sección |
| `--fs-32` | 32–40 px con `clamp()` | `h1` de página |

Alto de línea: `--lh-tight: 1.15` para títulos, `--lh-snug: 1.35` para subtítulos y
`--lh-base: 1.6` para párrafos.

### 2.3 Espaciado, radios y sombras

- Espaciado: `--space-1` 4 px, `--space-2` 8 px, `--space-4` 16 px, `--space-5` 24 px,
  `--space-6` 32 px. Los valores `--space-3` (12 px) y `--space-7` (48 px) son apoyo.
- Radios: `--radius-sm` 6 px, `--radius-md` 10 px, `--radius-lg` 14 px,
  `--radius-xl` 20 px y `--radius-pill` para badges.
- Sombras: `--shadow-sm` para tarjetas, `--shadow-md` para hover elevado y
  `--shadow-lg` para diálogos y toast.
- Movimiento: `--duration: 160ms` con `--ease`. Todo se anula con
  `prefers-reduced-motion: reduce`.

### 2.4 Layout

- Sidebar fijo de `--sidebar-width` (264 px, 236 px bajo 1180 px).
- `.content-wrap` con `max-width: 1240px` para que las líneas no se vuelvan ilegibles.
- Topbar sticky de `--topbar-height` (64 px; 60 px en móvil).
- Bajo **768 px** el sidebar pasa a panel deslizante y el menú se abre con el botón
  `.menu-toggle` (`aria-expanded`, `aria-controls="sidebar"`), se cierra con Esc, con el
  scrim o con el botón `.sidebar-close`. Mientras está cerrado en móvil, el panel queda
  `inert` para que sus enlaces no reciban foco.

## 3. Componentes

### Botones

```html
<button class="btn primary" type="submit">Guardar</button>
<a class="btn secondary" th:href="@{/productos}">Cancelar</a>
<button class="btn danger" type="submit">Anular</button>
<button class="btn ghost" type="button">Ver detalle</button>
<button class="btn" type="button" disabled>No disponible</button>
```

- `.primary`: acción principal, fondo `--action-primary-bg`.
- `.secondary`: acción alternativa con borde.
- `.danger` / `.danger-btn`: acción destructiva. Se conserva `.danger-btn` por
  compatibilidad con las plantillas existentes.
- `.ghost`: acción terciaria sin fondo.
- `.small`, `.full`, `.icon-btn`.
- Estados: `:hover`, `:focus-visible` (2 px + offset 2 px), `:disabled` y
  `.is-loading` (spinner + `aria-busy` en el formulario).

### Tarjetas

```html
<section class="card" aria-labelledby="titulo-lotes">
  <div class="card-heading">
    <h2 id="titulo-lotes">Lotes y ubicaciones</h2>
    <a class="text-link" th:href="@{/bodega}">Ir a bodega →</a>
  </div>
  <div class="table-wrap">…</div>
  <div class="card-note">Texto de apoyo.</div>
</section>
```

`.card` es la superficie base. `.card-heading` separa título y acción; `.card-note`
cierra con contexto. El borde y la sombra son deliberadamente suaves para no competir
con el contenido.

### Tablas

```html
<div class="table-toolbar">
  <label class="sr-only" for="filtro-productos">Filtrar productos de esta página</label>
  <input class="table-filter" id="filtro-productos" type="search"
         placeholder="Filtrar esta tabla…" autocomplete="off"
         data-table-filter="#tabla-productos">
  <span class="table-count" data-table-count aria-live="polite"></span>
</div>
<div class="table-wrap">
  <table class="table" id="tabla-productos">
    <caption class="sr-only">Productos con existencias y ubicación</caption>
    <thead>
      <tr><th scope="col">Producto</th><th scope="col" class="numeric">Disponible</th></tr>
    </thead>
    <tbody>
      <tr th:each="r : ${rows}">…</tr>
      <tr th:if="${#lists.isEmpty(rows)}" data-empty-row>…</tr>
    </tbody>
  </table>
</div>
```

La tabla base tiene zebra suave, `thead` sticky, cabeceras en mayúsculas, scroll
horizontal en `.table-wrap` y `min-width` para no aplastar columnas. El filtro
`.table-filter` es del lado del cliente: oculta filas, actualiza el conteo dentro de
`aria-live` y agrega una fila «No hay resultados» cuando corresponde. Marca la fila
vacía del servidor con `data-empty-row` para que el filtro sepa distinguirla.

### Badges

```html
<span class="badge badge--apto">Apto</span>
<span class="badge badge--retenido">Retenido</span>
<span class="badge badge--vencido">Vencido</span>
<span class="badge badge--por-vencer">Por vencer</span>
<span class="badge neutral">7 productos</span>
```

Además de las clases semánticas se mantienen `mint`, `yellow`, `red`, `purple` y
`neutral` que ya usaban las plantillas. Los estados de calidad usan `badge--apto` /
`badge--retenido`; los vencimientos usan `badge--vencido` / `badge--por-vencer`.

### Campos

```html
<div class="field">
  <label for="sku">Código del producto <span aria-hidden="true">*</span><span class="sr-only"> (obligatorio)</span></label>
  <input id="sku" name="sku" required maxlength="40" pattern="[A-Za-z0-9_-]+"
         autocomplete="off" aria-describedby="sku-hint sku-error" aria-invalid="false">
  <small class="field__hint" id="sku-hint">Un código único y fácil de reconocer.</small>
  <p class="field__error" id="sku-error" role="alert"></p>
</div>
```

- `label for` siempre; el asterisco visual es `aria-hidden` y un `.sr-only` dice
  «(obligatorio)».
- `aria-describedby` apunta al hint y al error; el párrafo de error queda vacío cuando
  no hay error y `.field__error:empty` lo oculta.
- `aria-invalid` lo aplica Thymeleaf para errores de servidor y `app.js` para errores de
  cliente.
- `required`, `minlength`, `maxlength`, `pattern`, `min`, `max`, `step` reflejan reglas
  del formulario. La validación de cliente solo cubre obligatorios, longitudes y
  formatos; el servidor sigue siendo la autoridad.

### Alertas

```html
<div class="notice danger alert alert--error" role="alert">
  <strong>Venta anulada.</strong>
  <p>Motivo…</p>
</div>
```

Se mantiene `.notice` y se agrega `.alert--success|error|warning|info` como modificador
semántico. Los errores de formulario y las confirmaciones usan `role="alert"`; los
mensajes de éxito usan `role="status"`.

### Vacío

```html
<div class="empty empty-state">
  <span aria-hidden="true">▦</span>
  <h3>Sin productos para mostrar</h3>
  <p>No hay productos que coincidan con esta búsqueda.</p>
  <a class="btn secondary" th:href="@{/productos}">Limpiar la búsqueda</a>
</div>
```

Se usa en catálogo, bodega, ventas, movimientos, alertas y tablero. Cada vacío ofrece
una acción concreta (limpiar, agregar, registrar entrada o registrar la primera venta).

### Skeleton

```html
<div class="skeleton skeleton-title" aria-hidden="true"></div>
<div class="skeleton skeleton-card" aria-hidden="true"></div>
```

Se define para futuros estados de carga de contenido. Las páginas actuales se renderizan
en el servidor, por lo que el skeleton no reemplaza datos reales.

### Toast

```js
toast('Venta registrada.', { type: 'success' });
toast('Revisa los campos marcados.', { type: 'error' });
```

El toast se construye sin dependencias dentro de `#toast-region`, que es una región
`aria-live="polite"`. El error usa `role="alert"`. Se cierra solo o con su botón
«Cerrar notificación».

### Confirmación

```html
<form method="post" data-confirm="Se devolverán todas las cantidades al inventario."
      data-confirm-title="Anular la venta" data-confirm-label="Anular venta">
```

`app.js` intercepta el envío y abre `<dialog id="confirm-dialog">`; no se usa
`confirm()` nativo. El diálogo atrapa el foco, se cierra con Esc y devuelve el foco al
origen. Para confirmar solo en ciertos valores:

```html
<form data-confirm="…" data-confirm-if="[name='quality']" data-confirm-if-value="RETENIDO">
```

### Navegación y menú móvil

```html
<button class="menu-toggle" type="button" data-menu-toggle
        aria-expanded="false" aria-controls="sidebar">…</button>
<aside class="sidebar" id="sidebar">…</aside>
<div class="sidebar-scrim" data-menu-close hidden></div>
```

El botón alterna `aria-expanded`, el scrim se muestra y el sidebar deja de ser `inert`.
Esc cierra y devuelve el foco al botón; en escritorio el sidebar nunca queda inerte.

### Impresión

`sale-detail.html` incluye un encabezado `.print-only.print-header`, un pie
`.print-only.print-footer` y un botón `data-print`. En `@media print` se ocultan
sidebar, topbar, botones, filtros y pie de página; se quita la sombra de las tarjetas,
se muestra el encabezado del comprobante y la tabla se imprime sin scroll. El texto
impreso incluye el aviso de que es un registro interno.

## 4. Accesibilidad aplicada

Checklist por punto, aplicado a las 16 plantillas:

- [x] `lang="es"` en `layout.html` y `login.html`.
- [x] Skip link «Saltar al contenido» como primer elemento del `body`, apuntando a
      `#contenido` (`main` con ese id en todas las vistas).
- [x] Landmarks: `header.topbar`, `nav` con `aria-label`, `main`, `footer` y `aside` en
      las vistas con layout; el login usa `main` y una sección de presentación, sin
      navegación interna.
- [x] Un `h1` por página y jerarquía `h1 → h2 → h3`; las tarjetas usan `h2` y los
      bloques internos `h3`.
- [x] `label for` en todos los campos; `autocomplete` correcto en usuario, contraseña,
      nombre, teléfono y organización.
- [x] `required`, longitudes, `pattern`, `min`, `max`, `step`; validación de cliente con
      mensaje por campo y `aria-describedby` + `aria-invalid`.
- [x] Mensajes de error con `role="alert"`; mensajes de éxito con `role="status"`.
- [x] Tablas con `<caption>` (visible solo para lectores) y `<th scope="col">`; el
      conteo del filtro se anuncia en `aria-live="polite"`.
- [x] Botones de icono con `aria-label` (menú, cerrar sesión, quitar producto, ver
      producto/venta, cerrar aviso, cerrar menú).
- [x] Foco visible global `:focus-visible` de 2 px con offset 2 px. En el sidebar y el
      panel de login el anillo es dorado para contrastar con el fondo oscuro.
- [x] Confirmaciones destructivas con `<dialog>` nativo; sin `confirm()`.
- [x] Menú móvil con `aria-expanded`, `aria-controls`, cierre con Esc, foco inicial en
      «Cerrar menú», `inert` en el panel cerrado y en el contenido de fondo mientras el
      menú está abierto.
- [x] Regiones vivas: total de venta, conteo de tabla, toast y avisos flash.
- [x] `prefers-reduced-motion: reduce` desactiva animaciones/transiciones y el giro del
      spinner.
- [x] Modo oscuro con `prefers-color-scheme` y `color-scheme` para que los controles
      nativos también cambien.
- [x] Área interactiva mínima de 44 px en botones y campos; 32 px en el cierre del toast
      (por sobre el mínimo AA de 24 px de WCAG 2.2).
- [x] Impresión: navegación oculta y comprobante limpio.

**Auditoría automática:** axe-core 4.10.2 (reglas WCAG 2.0/2.1 A y AA) sobre las 16
vistas no reportó violaciones. La auditoría automática no reemplaza una revisión con
lector de pantalla, pero cubre nombres accesibles, roles, etiquetas, landmarks,
contrastes de texto y orden de encabezados.

## 5. Contrastes usados

Ratios calculados con la fórmula WCAG 2.x sobre los colores finales. Todos los pares de
texto normal superan **4.5:1**; los textos grandes y los anillos de foco superan **3:1**.

### Modo claro

| Texto | Fondo | Ratio | Uso |
| --- | --- | --- | --- |
| `#1f2a23` | `#ffffff` | 14.85 | Texto principal en tarjetas |
| `#1f2a23` | `#f6f7f2` | 13.80 | Texto principal sobre la página |
| `#5b665e` | `#ffffff` | 5.99 | Texto secundario |
| `#5b665e` | `#f6f7f2` | 5.56 | Texto secundario en página |
| `#69746b` | `#f6f7f2` | 4.52 | Pie de página y texto sutil |
| `#ffffff` | `#2f5a3c` | 7.93 | Botón primario |
| `#ffffff` | `#9b2f2a` | 7.41 | Botón de peligro |
| `#14261b` | `#d7e9bd` | 12.31 | Navegación activa |
| `#c4d5c0` | `#14261b` | 10.30 | Enlaces del sidebar |
| `#b8cbb4` | `#14261b` | 9.25 | Subtítulo de marca |
| `#becdb4` | `#14261b` | 9.51 | Texto del panel de login |
| `#2e5940` | `#ffffff` | 8.02 | Enlaces de texto |
| `#23603a` | `#e9f5ec` | 6.68 | Aviso de éxito |
| `#9b2f2a` | `#fceceb` | 6.47 | Aviso de error |
| `#7a5200` | `#fdf3dc` | 6.27 | Aviso de advertencia |
| `#24526b` | `#eaf3f8` | 7.49 | Aviso informativo |
| `#5a467e` | `#f1ebf9` | 6.89 | Badge violeta |
| `#1f5a34` | `#f6f7f2` | 7.59 | Anillo de foco |

### Modo oscuro

| Texto | Fondo | Ratio | Uso |
| --- | --- | --- | --- |
| `#e8eee6` | `#18221b` | 13.87 | Texto principal |
| `#b9c6bc` | `#18221b` | 9.25 | Texto secundario |
| `#102015` | `#9fcb85` | 9.16 | Botón primario |
| `#ffffff` | `#b3413b` | 5.62 | Botón de peligro |
| `#a8cc9b` | `#18221b` | 9.17 | Enlaces de texto |
| `#f0cf8a` | `#101711` | 12.14 | Anillo de foco |
| `#a7e3b4` | `#1d3a25` | 8.48 | Aviso de éxito |
| `#f3b4ae` | `#3a1e1c` | 8.64 | Aviso de error |
| `#f0cf8a` | `#3a3018` | 8.66 | Aviso de advertencia |
| `#a9c6dc` | `#1c2f3a` | 7.78 | Aviso informativo |
| `#d3c4ea` | `#2b2340` | 9.07 | Badge violeta |

Los pares de estado (fondo y borde) salen de los tokens `--success-*`, `--danger-*`,
`--warning-*`, `--info-*` y `--violet-*`; si se cambia uno, hay que recalcular el par
completo y actualizar esta tabla.

## 6. Búsqueda y estados de carga

- `app.js` agrega un filtro de cliente a cada `input.table-filter[data-table-filter]`.
  El conteo se escribe en `[data-table-count]` con `aria-live="polite"`. Las filas
  `data-detail-row` (herramientas de un lote) nunca se muestran por error durante el
  filtrado.
- Los formularios con `data-validate` desactivan la validación nativa
  (`novalidate` desde JS) y muestran mensajes propios; si JavaScript no carga, el HTML
  sigue exigiendo `required`.
- Al enviar, los botones se deshabilitan, aparece un `.spinner` y el formulario recibe
  `aria-busy="true"`. Se evita el doble envío con `data-submitting`. Si la navegación se
  restaura desde caché, `pageshow` limpia el estado.

## 7. Impresión

- La hoja incluye `@page { margin: 16mm 14mm; }`.
- `@media print` oculta sidebar, topbar, filtros, botones, formularios, notas y pie, y
  muestra `.print-only`.
- `sale-detail.html` muestra un encabezado con marca, fecha, responsable, pago y estado,
  la tabla de líneas y el total. También se imprime el aviso de venta anulada cuando
  corresponde.

## 8. Compatibilidad con las pruebas y el backend

**No se renombró ni se eliminó ningún `id`, `name` ni clase existente.** Las plantillas
conservan todos los `th:*` y los `name` de formularios que usa Spring.

Se agregaron:

- Ids: `sidebar`, `contenido`, `toast-region`, `confirm-dialog`, `confirm-dialog-title`,
  `confirm-dialog-message`, `registro-form`, `registro-title`, tablas `tabla-*`, filtros
  `filtro-*`, hints `*-hint` y errores `*-error`.
- Clases: `skip-link`, `menu-toggle`, `sidebar-scrim`, `sidebar-close`, `field`,
  `field__hint`, `field__error`, `table`, `table-toolbar`, `table-filter`,
  `table-count`, `table-filter-empty`, `alert`, `alert--*`, `empty-state`, `skeleton`,
  `toast`, `toast--*`, `confirm-dialog`, `dialog-card`, `dialog-actions`, `badge--*`,
  `print-only`, `print-header`, `print-meta`, `print-footer`, `sale-receipt`,
  `is-loading`, `spinner` y `no-print`.
- Atributos de comportamiento: `data-validate`, `data-no-validate`, `data-no-loading`,
  `data-confirm*`, `data-table-filter`, `data-table-count`, `data-empty-row`,
  `data-detail-row`, `data-print`, `data-menu-toggle`, `data-menu-close`.

`danger-btn` se mantiene y comparte estilo con `.btn.danger`. Los badges `mint`,
`yellow`, `red`, `purple` y `neutral` siguen existiendo junto a las variantes
semánticas.

## 9. Cómo extenderlo

1. **Tokens primero.** Si un color o medida no existe, agrega el token en `:root` y su
   equivalente oscuro; no escribas un hexadecimal en el componente.
2. **Reutiliza componentes.** Para una acción nueva usa `.btn`; para una sección,
   `.card`; para un listado, `.table` con `caption` y `scope`; para un vacío,
   `.empty-state` con una acción.
3. **Formularios completos.** Cada campo nuevo necesita `.field`, `label for`, hint con
   id, párrafo de error con id, `aria-describedby` y `aria-invalid`. Si el error lo
   produce el servidor, usa `th:errors` o `#fields.errors(...)`; si es de formato, deja
   que `app.js` lo complete.
4. **Confirmaciones.** Todo formulario que anule, archive o cambie un estado restrictivo
   lleva `data-confirm`, `data-confirm-title` y `data-confirm-label`.
5. **Tablas.** Agrega `<caption class="sr-only">` y `scope="col"`. Si la tabla es
   listable, agrega el bloque `.table-toolbar` con `data-table-filter` y
   `data-table-count`.
6. **Estados vacíos.** La fila vacía del servidor debe llevar `data-empty-row` para que
   el filtro de cliente no la esconda por accidente.
7. **Estados de carga.** No dupliques lógica de envío: `app.js` ya deshabilita, muestra
   spinner y bloquea el doble envío en formularios que no tengan `data-no-loading`.
8. **Móvil.** Prueba a 390 × 844. El sidebar no debe quedar enfocable cuando está
   cerrado (`inert`) y las tablas deben poder desplazarse horizontalmente.
9. **Sin JS.** En escritorio el contenido y la navegación siguen funcionando; en móvil
   el menú deslizante necesita JavaScript, igual que los filtros de tabla y las
   confirmaciones. El HTML conserva `required` y las etiquetas para cuando el script no
   carga.

## 10. Verificación local

- Sintaxis CSS: `npx --yes stylelint@16 Frontend/static/assets/app.css --config <config>`
  con una configuración vacía de reglas (o la del proyecto, si se agrega). Debe salir con
  código 0 y sin errores de parseo.
- JavaScript: `node --check Frontend/static/assets/app.js`.
- Render: levantar la app Spring con MariaDB y recorrer las 16 vistas; no debe aparecer
  ningún error de Thymeleaf en el log ni un 500.
- Accesibilidad: axe-core con las etiquetas `wcag2a`, `wcag2aa`, `wcag21a`,
  `wcag21aa`. Resultado esperado: 0 violaciones.
- Capturas: `playwright-core` con el Edge instalado
  (`chromium.launch({ channel: 'msedge' })`). Las capturas viven en
  `docs/screenshots/` y usan 1440 px de ancho (390 × 844 en móvil) con el alto ajustado al contenido, en modo claro
  salvo que se indique lo contrario.

## 11. Limitaciones conocidas

- Los mensajes de validación del servidor son los que genera Bean Validation en
  español; el cliente agrega mensajes propios, pero no reemplaza ni duplica reglas de
  negocio.
- No se agregó paginación ni búsqueda de servidor nueva: el filtro de tabla es de
  cliente sobre las filas ya renderizadas.
- El skeleton está definido como componente, pero las pantallas actuales son SSR y no
  tienen un estado de carga inicial que lo use.
- El modo oscuro sigue la preferencia del sistema; no hay selector manual ni
  persistencia.

## 12. Registro de esta entrega

### 12.1 Cambios por plantilla

| Plantilla | Cambios principales |
| --- | --- |
| `layout.html` | Skip link; `main` destino; `header`/`nav`/`footer` con etiquetas; `aria-current`; menú móvil (`aria-expanded`, `inert`, scrim, cierre con Esc); `#toast-region`; `<dialog>` de confirmación; aviso flash `role="status"`; `time` con `datetime`. |
| `login.html` | Skip link; `main#contenido`; campos con `.field`, `aria-describedby`, resumen de error `role="alert"`; autocomplete correcto; `data-validate`; estructura visual de dos paneles conservada. |
| `dashboard.html` | Aviso de vencidos con `role="alert"`; `.empty-state` con acciones; badges semánticos en vencimientos; iconos decorativos con `aria-hidden`. |
| `products.html` | Encabezado de tarjeta; `<caption>` y `scope="col"`; `.table-toolbar` con filtro de cliente; `aria-live` para el conteo; vacío con acciones; `aria-label` dinámico en el enlace de fila. |
| `product-detail.html` | Tablas con caption/scope; vacíos con acción; badge `apto`/`retenido`; confirmación de archivado; `aria-labelledby` en la sección de error. |
| `product-form.html` | Un `.field` por control; hint + error + `aria-describedby` + `aria-invalid`; `required` en categoría/unidad; asterisco accesible; errores de servidor visibles. |
| `receipt-form.html` | Igual patrón de campos y errores; hints para producto, cantidad, vencimiento y calidad; select de producto con hint de productos activos. |
| `sale-form.html` | Campos de ubicación/pago con errores; fila de venta con errores por campo y reenumeración accesible al clonar; filtro local por nombre/SKU (`aria-label`); total con `aria-live`; aviso si falta catálogo; `data-validate`; botón GET «Ver disponibilidad» como fallback sin JavaScript para filtrar por ubicación. |
| `sale-detail.html` | Encabezado y pie `.print-only`; botón de impresión; caption/scope; previsualización del comprobante; confirmación de anulación con `<dialog>`; campo de motivo con hint/error. |
| `sales.html` | Encabezado de tarjeta; filtro de cliente con conteo live; vacío con acción para registrar la primera venta; `aria-label` por fila. |
| `warehouse.html` | Encabezado de tarjeta; filtro de cliente; vacío con acciones; badge `apto`/`retenido`; confirmación condicional al retener un lote; `aria-label` y `aria-expanded` en «Gestionar»; `data-detail-row` para que el filtro no abra herramientas ocultas. |
| `movements.html` | Encabezado de tarjeta; búsqueda de servidor con `role="search"`; filtro de cliente; vacío con acción; caption/scope. |
| `alerts.html` | Dos tablas con caption/scope; dos filtros de cliente con conteo; badges semánticos de vencimiento; vacíos con acciones. |
| `catalog.html` | Formulario con `id` y título asociado; `.field` por rama (ubicación/proveedor/personal); errors/hints/aria; vacío con acción; autocomplete adecuado. |
| `account.html` | Campos `.field`; hints de contraseña; errores por campo con `role="alert"`; `aria-describedby`; `data-validate` con confirmación de coincidencia. |
| `error.html` | `main#contenido`; `aria-labelledby` en la tarjeta; mensaje con `role="alert"`; jerarquía de encabezado. |
| `static/assets/app.css` | Sistema de tokens claro/oscuro; escala tipográfica; componentes; layout responsive; foco; movimiento reducido; impresión. |
| `static/assets/app.js` | `toast()`, `confirmar()`, validación por campo, estados de carga y doble envío, filtro de tablas con conteo live, menú móvil, confirmaciones `data-confirm`, impresión. |

### 12.2 Ids y clases existentes

No se renombró ni se eliminó ningún `id`, `name` o clase existente. Se agregaron los
ids y clases listados en §8. `danger-btn` se conserva como alias visual de
`.btn.danger`; los badges `mint`, `yellow`, `red`, `purple` y `neutral` siguen
disponibles.

### 12.3 Capturas

Generadas con `playwright-core` y el Edge instalado
(`chromium.launch({ channel: 'msedge' })`), en modo claro y con datos de demostración
locales:

| Archivo | Vista | Tamaño |
| --- | --- | --- |
| `screenshots/catalogo.png` | Catálogo en escritorio | 1440 × 1185 |
| `screenshots/venta.png` | Detalle de venta | 1440 × 1083 |
| `screenshots/bodega.png` | Bodega | 1440 × 1336 |
| `screenshots/login.png` | Ingreso | 1440 × 1000 |
| `screenshots/movil-catalogo.png` | Catálogo en móvil | 390 × 844 |
| `screenshots/venta-impresion.png` | Comprobante en `@media print` | 1440 × 1000 |

### 12.4 Verificación ejecutada

La aplicación se levantó con MariaDB 11.4 en Docker (puerto 3311), variables `DB_URL`,
`DB_USER`, `DB_PASSWORD` y `ADMIN_PASSWORD`, y
`mvn -f Backend/pom.xml spring-boot:run` con Maven 3.9.16 local (este worktree no
versiona `mvnw.cmd`). Los datos de demostración usados en las capturas quedaron solo en
esa base local, no en el repositorio.

- `node --check Frontend/static/assets/app.js` → sin errores.
- `npx --yes stylelint@16.23.0 Frontend/static/assets/app.css --config <config-vacío>`
  → código 0, sin errores de parseo.
- Render de las 16 vistas con la app Spring + MariaDB: todas respondieron 200 y sin
  errores de Thymeleaf ni de JavaScript en consola.
- axe-core 4.10.2 (WCAG 2.0/2.1 A y AA): 0 violaciones en las 16 vistas, en menú móvil
  abierto, diálogo abierto, modo oscuro y formulario en modo oscuro.
- Pruebas de interacción: menú móvil con `aria-expanded` e `inert`; filtro de tabla
  (`queso` → 2 de 7), fila «sin resultados»; validación de producto y venta con foco en
  el primer campo inválido; `<dialog>` de anulación; estado de carga (`aria-busy`,
  spinner, botón deshabilitado); impresión con navegación oculta.


'use strict';

/* =========================================================================
   Emporio · interacciones de la interfaz
   Sin dependencias. Mejora progresiva: el HTML funciona sin este archivo,
   salvo el menú móvil, las confirmaciones y los estados de carga.
   ========================================================================= */

const $ = (selector, root = document) => root.querySelector(selector);
const $$ = (selector, root = document) => Array.from(root.querySelectorAll(selector));
const prefersReducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
const clp = value => new Intl.NumberFormat('es-CL', { style: 'currency', currency: 'CLP', maximumFractionDigits: 0 }).format(value);

/* Los formularios con validación propia desactivan la burbuja nativa para poder
   mostrar mensajes por campo, en español y con aria-describedby. */
$$('form[data-validate]').forEach(form => { form.noValidate = true; });

/* ------------------------------- 1. Toast ------------------------------- */
function toast(message, options = {}) {
  if (!message) return null;
  const config = typeof options === 'string' ? { type: options } : options;
  const type = config.type || 'info';
  const duration = Number.isFinite(config.duration) ? config.duration : 6000;
  let region = document.getElementById('toast-region');
  if (!region) {
    region = document.createElement('div');
    region.id = 'toast-region';
    region.className = 'toast-region';
    region.setAttribute('role', 'region');
    region.setAttribute('aria-label', 'Notificaciones');
    region.setAttribute('aria-live', 'polite');
    document.body.append(region);
  }
  const item = document.createElement('div');
  item.className = `toast toast--${type}`;
  item.setAttribute('role', type === 'error' ? 'alert' : 'status');
  const text = document.createElement('span');
  text.className = 'toast__message';
  text.textContent = message;
  const close = document.createElement('button');
  close.type = 'button';
  close.className = 'toast__close';
  close.setAttribute('aria-label', 'Cerrar notificación');
  close.textContent = '×';
  item.append(text, close);
  region.append(item);

  let timer = duration > 0 ? window.setTimeout(remove, duration) : null;
  function remove() {
    if (timer) window.clearTimeout(timer);
    item.remove();
  }
  close.addEventListener('click', remove);
  item.addEventListener('mouseenter', () => { if (timer) window.clearTimeout(timer); });
  item.addEventListener('focusin', () => { if (timer) window.clearTimeout(timer); });
  return item;
}
window.toast = toast;

/* ----------------------------- 2. Confirmar ----------------------------- */
function confirmar(options = {}) {
  const config = typeof options === 'string' ? { message: options } : options;
  const dialog = document.getElementById('confirm-dialog');
  if (!dialog || typeof dialog.showModal !== 'function' || dialog.open) return Promise.resolve(false);

  const title = $('#confirm-dialog-title', dialog);
  const message = $('#confirm-dialog-message', dialog);
  const accept = $('[data-confirm-accept]', dialog);
  const cancel = $('[data-confirm-cancel]', dialog);
  if (title) title.textContent = config.title || 'Confirmar acción';
  if (message) message.textContent = config.message || '¿Deseas continuar?';
  if (accept) {
    accept.textContent = config.confirmLabel || 'Confirmar';
    accept.classList.toggle('danger', config.danger !== false);
    accept.classList.toggle('secondary', config.danger === false);
  }
  if (cancel) cancel.textContent = config.cancelLabel || 'Cancelar';
  dialog.returnValue = '';

  return new Promise(resolve => {
    const onClose = () => {
      dialog.removeEventListener('close', onClose);
      const accepted = dialog.returnValue === 'confirm';
      if (!accepted && cancel) cancel.blur();
      resolve(accepted);
    };
    dialog.addEventListener('close', onClose);
    dialog.showModal();
    if (cancel) cancel.focus();
  });
}
window.confirmar = confirmar;

/* ------------------------- 3. Validación de formularios ----------------- */
const FIELD_SELECTOR = 'input:not([type="hidden"]):not([type="submit"]):not([type="button"]):not([type="reset"]):not([disabled]), select:not([disabled]), textarea:not([disabled])';

function norm(value) {
  return String(value ?? '')
    .toLocaleLowerCase('es-CL')
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .trim();
}

function ensureErrorNode(field) {
  const id = field.id ? `${field.id}-error` : `field-${Math.random().toString(36).slice(2)}-error`;
  let node = document.getElementById(id);
  if (!node) {
    const fieldBox = field.closest('.field');
    if (!fieldBox) return null;
    node = document.createElement('p');
    node.className = 'field__error';
    node.id = id;
    node.setAttribute('role', 'alert');
    fieldBox.append(node);
  }
  if (!field.id) field.id = id.replace(/-error$/, '');
  const describedBy = new Set((field.getAttribute('aria-describedby') || '').split(/\s+/).filter(Boolean));
  describedBy.add(node.id);
  field.setAttribute('aria-describedby', Array.from(describedBy).join(' '));
  return node;
}

function clearFieldError(field) {
  const node = field.id ? document.getElementById(`${field.id}-error`) : null;
  if (node && node.dataset.clientError === 'true') {
    node.textContent = '';
    delete node.dataset.clientError;
  }
  if (field.dataset.clientInvalid === 'true') {
    field.removeAttribute('aria-invalid');
    delete field.dataset.clientInvalid;
  }
}

function setFieldError(field, message) {
  const node = ensureErrorNode(field);
  if (!node) return false;
  node.textContent = message;
  node.dataset.clientError = 'true';
  field.setAttribute('aria-invalid', 'true');
  field.dataset.clientInvalid = 'true';
  return true;
}

function validateField(field) {
  const value = field.value ?? '';
  const trimmed = value.trim();
  const required = field.required;
  const name = field.name || '';
  const id = field.id || '';
  const type = field.type;

  if (required && (type === 'checkbox' || type === 'radio')) {
    if (!field.checked) return 'Debes seleccionar esta opción.';
  } else if (required && trimmed === '') {
    return 'Este campo es obligatorio.';
  }

  if (trimmed === '') return null;

  if (field.minLength > 0 && value.length < field.minLength) {
    return `Escribe al menos ${field.minLength} caracteres.`;
  }
  if (field.maxLength > 0 && value.length > field.maxLength) {
    return `Usa como máximo ${field.maxLength} caracteres.`;
  }

  if (field.pattern) {
    let pattern = null;
    try { pattern = new RegExp(`^(?:${field.pattern})$`); } catch { pattern = null; }
    if (pattern && !pattern.test(value)) {
      if (id === 'sku') return 'El código solo admite letras, números, guion y guion bajo.';
      if (id === 'username') return 'Solo letras, números, puntos, guiones y guion bajo.';
      return 'Revisa el formato de este campo.';
    }
  }

  if (type === 'email' && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(value)) {
    return 'Escribe un correo válido.';
  }

  if (type === 'number' || type === 'range') {
    if (value !== '' && Number.isNaN(Number(value))) return 'Escribe un número válido.';
    if (field.min !== '' && Number(value) < Number(field.min)) {
      if (id === 'quantity' || name === 'quantities') return `La cantidad debe ser al menos ${field.min}.`;
      return `El valor mínimo es ${field.min}.`;
    }
    if (field.max !== '' && Number(value) > Number(field.max)) {
      if (name === 'quantities') return 'La cantidad supera lo disponible.';
      return `El valor máximo es ${field.max}.`;
    }
  }

  if (type === 'date') {
    if (field.min && value < field.min) return `La fecha no puede ser anterior a ${field.min}.`;
    if (field.max && value > field.max) return `La fecha no puede ser posterior a ${field.max}.`;
  }

  return null;
}

function validateForm(form) {
  let firstInvalid = null;
  let count = 0;

  $$(FIELD_SELECTOR, form).forEach(field => {
    const message = validateField(field);
    if (message) {
      if (setFieldError(field, message) && !firstInvalid) firstInvalid = field;
      count += 1;
    } else {
      clearFieldError(field);
    }
  });

  const newPassword = form.querySelector('[name="newPassword"]');
  const confirmation = form.querySelector('[name="confirmation"]');
  if (newPassword && confirmation && confirmation.value && newPassword.value !== confirmation.value) {
    if (setFieldError(confirmation, 'Las contraseñas no coinciden.')) {
      if (!firstInvalid) firstInvalid = confirmation;
      count += 1;
    }
  }

  if (firstInvalid) {
    if (typeof firstInvalid.scrollIntoView === 'function') {
      firstInvalid.scrollIntoView({ block: 'center', behavior: prefersReducedMotion ? 'auto' : 'smooth' });
    }
    firstInvalid.focus({ preventScroll: true });
    toast('Revisa los campos marcados.', { type: 'error' });
    return false;
  }
  return true;
}

/* -------------------------- 4. Estados de carga ------------------------- */
const loadingForms = new Set();

function submitButtons(form, submitter) {
  const buttons = $$('button, input[type="submit"]', form).filter(button => {
    const type = button.getAttribute('type');
    return !type || type === 'submit';
  });
  if (submitter && submitter.matches && submitter.matches('button, input[type="submit"]')) {
    return [submitter, ...buttons.filter(button => button !== submitter)];
  }
  return buttons;
}

function startLoading(form, submitter) {
  if (form.hasAttribute('data-no-loading')) return;
  form.dataset.submitting = 'true';
  form.setAttribute('aria-busy', 'true');
  loadingForms.add(form);
  submitButtons(form, submitter).forEach(button => {
    if (button.disabled) return;
    button.disabled = true;
    button.classList.add('is-loading');
    if (!button.querySelector('.spinner')) {
      const spinner = document.createElement('span');
      spinner.className = 'spinner';
      spinner.setAttribute('aria-hidden', 'true');
      button.prepend(spinner);
    }
  });
}

function resetLoading() {
  loadingForms.forEach(form => {
    form.removeAttribute('aria-busy');
    delete form.dataset.submitting;
    $$('.spinner', form).forEach(spinner => spinner.remove());
    $$('.is-loading', form).forEach(button => {
      button.classList.remove('is-loading');
      button.disabled = false;
    });
    if (form.hasAttribute('data-loading-submit')) form.removeAttribute('data-loading-submit');
  });
  loadingForms.clear();
}
window.addEventListener('pageshow', resetLoading);

/* ------------------------ 5. Envío de formularios ----------------------- */
function needsConfirmation(form) {
  if (!form.hasAttribute('data-confirm')) return false;
  const selector = form.getAttribute('data-confirm-if');
  const expected = form.getAttribute('data-confirm-if-value');
  if (selector && expected) {
    const control = form.querySelector(selector);
    return !!control && control.value === expected;
  }
  return true;
}

let confirmingForm = null;

document.addEventListener('submit', event => {
  const form = event.target;
  if (!(form instanceof HTMLFormElement)) return;

  if (confirmingForm === form) {
    event.preventDefault();
    return;
  }
  // Botones de vista previa (GET) sobre formularios POST: navegan sin validar la venta.
  if (event.submitter && event.submitter.hasAttribute('formmethod')) {
    const method = (event.submitter.getAttribute('formmethod') || 'get').toLowerCase();
    if (method === 'get') return;
  }
  if (form.dataset.submitting === 'true') {
    event.preventDefault();
    return;
  }

  const alreadyConfirmed = form.dataset.confirmed === 'true';
  form.dataset.confirmed = '';

  if (form.hasAttribute('data-validate') && !validateForm(form)) {
    event.preventDefault();
    return;
  }

  if (!alreadyConfirmed && needsConfirmation(form)) {
    event.preventDefault();
    confirmingForm = form;
    const submitter = event.submitter;
    confirmar({
      title: form.getAttribute('data-confirm-title') || 'Confirmar acción',
      message: form.getAttribute('data-confirm') || '¿Deseas continuar?',
      confirmLabel: form.getAttribute('data-confirm-label') || 'Confirmar',
      danger: form.getAttribute('data-confirm-variant') !== 'primary'
    }).then(accepted => {
      confirmingForm = null;
      if (!accepted) return;
      form.dataset.confirmed = 'true';
      if (typeof form.requestSubmit === 'function') {
        form.requestSubmit(submitter && !submitter.disabled ? submitter : undefined);
      } else {
        form.submit();
      }
    });
    return;
  }

  startLoading(form, event.submitter);
});

/* Limpia el error del campo mientras la persona corrige. */
document.addEventListener('input', event => {
  const field = event.target;
  if (field instanceof HTMLInputElement || field instanceof HTMLSelectElement || field instanceof HTMLTextAreaElement) {
    if (field.dataset.clientInvalid === 'true') clearFieldError(field);
  }
});
document.addEventListener('change', event => {
  const field = event.target;
  if (field instanceof HTMLSelectElement || field instanceof HTMLInputElement) {
    if (field.dataset.clientInvalid === 'true') clearFieldError(field);
  }
});

/* ---------------------------- 6. Menú móvil ----------------------------- */
const menuToggle = $('[data-menu-toggle]');
const sidebar = document.getElementById('sidebar');
const workspace = $('.workspace');
const scrim = $('.sidebar-scrim');
const mobileQuery = window.matchMedia('(max-width: 768px)');
let lastFocused = null;

function menuIsOpen() {
  return document.body.classList.contains('menu-open');
}

function setMenu(open, restoreFocus = true) {
  if (!sidebar) return;
  if (open) lastFocused = document.activeElement;
  document.body.classList.toggle('menu-open', open);
  if (menuToggle) {
    menuToggle.setAttribute('aria-expanded', String(open));
    menuToggle.setAttribute('aria-label', open ? 'Cerrar menú de navegación' : 'Abrir menú de navegación');
    const hiddenLabel = menuToggle.querySelector('.sr-only');
    if (hiddenLabel) hiddenLabel.textContent = open ? 'Cerrar menú de navegación' : 'Abrir menú de navegación';
  }
  if (scrim) scrim.hidden = !open;
  if (mobileQuery.matches) {
    sidebar.inert = !open;
    if (workspace) workspace.inert = open;
  } else {
    sidebar.inert = false;
    if (workspace) workspace.inert = false;
  }
  if (open) {
    const close = $('.sidebar-close', sidebar);
    (close || sidebar.querySelector('a, button'))?.focus();
  } else {
    if (workspace) workspace.inert = false;
    if (restoreFocus && lastFocused) lastFocused.focus();
  }
}

menuToggle?.addEventListener('click', () => setMenu(!menuIsOpen()));
$$('[data-menu-close]').forEach(button => button.addEventListener('click', () => setMenu(false)));
sidebar?.addEventListener('click', event => {
  if (event.target.closest('a') && menuIsOpen()) setMenu(false, false);
});
document.addEventListener('keydown', event => {
  if (event.key === 'Escape' && menuIsOpen()) setMenu(false);
});
const syncMenu = () => {
  if (mobileQuery.matches) {
    if (!menuIsOpen() && sidebar) sidebar.inert = true;
    if (!menuIsOpen() && workspace) workspace.inert = false;
  } else {
    if (menuIsOpen()) setMenu(false, false);
    if (sidebar) sidebar.inert = false;
    if (workspace) workspace.inert = false;
  }
};
(mobileQuery.addEventListener || mobileQuery.addListener)?.call(mobileQuery, 'change', syncMenu);
syncMenu();

/* --------------------------- 7. Otras acciones -------------------------- */
$$('[data-toggle]').forEach(button => {
  button.addEventListener('click', () => {
    const target = document.getElementById(button.dataset.toggle);
    if (!target) return;
    target.hidden = !target.hidden;
    button.setAttribute('aria-expanded', String(!target.hidden));
    if (!target.hidden) {
      const firstField = target.querySelector('input:not([type="hidden"]):not([disabled]), select, textarea, button');
      firstField?.focus({ preventScroll: true });
    } else {
      button.focus();
    }
  });
});

document.getElementById('go-back')?.addEventListener('click', () => history.back());
$$('[data-print]').forEach(button => button.addEventListener('click', () => window.print()));

/* ----------------------- 8. Filtro de tablas (cliente) ------------------ */
$$('input[data-table-filter]').forEach((input, index) => {
  const table = document.querySelector(input.dataset.tableFilter);
  if (!table || !table.tBodies.length) return;
  const tbody = table.tBodies[0];
  const toolbar = input.closest('.table-toolbar');
  const count = toolbar?.querySelector('[data-table-count]') || null;
  if (count && !count.id) count.id = `table-count-${index}`;
  if (count) input.setAttribute('aria-describedby', count.id);
  if (table.id) input.setAttribute('aria-controls', table.id);

  const serverEmptyRow = Array.from(tbody.rows).find(row => row.hasAttribute('data-empty-row')) || null;
  const rows = Array.from(tbody.rows).filter(row => row !== serverEmptyRow && !row.hasAttribute('data-detail-row'));
  let noMatchRow = null;
  const columns = table.tHead?.rows[0]?.cells.length || 1;

  function ensureNoMatchRow() {
    if (noMatchRow) return noMatchRow;
    noMatchRow = document.createElement('tr');
    noMatchRow.className = 'table-filter-empty-row';
    noMatchRow.hidden = true;
    const cell = document.createElement('td');
    cell.colSpan = columns;
    cell.className = 'table-filter-empty';
    noMatchRow.append(cell);
    tbody.append(noMatchRow);
    return noMatchRow;
  }

  function updateCount(visible) {
    if (!count) return;
    const noun = rows.length === 1 ? 'resultado' : 'resultados';
    count.textContent = input.value.trim()
      ? `Mostrando ${visible} de ${rows.length} ${noun}`
      : `${rows.length} ${noun}`;
  }

  function applyFilter() {
    const query = norm(input.value);
    let visible = 0;
    rows.forEach(row => {
      const matches = !query || norm(row.textContent).includes(query);
      row.hidden = !matches;
      if (matches) visible += 1;
    });
    if (serverEmptyRow) serverEmptyRow.hidden = rows.length > 0;
    if (rows.length > 0 && visible === 0) {
      const row = ensureNoMatchRow();
      row.hidden = false;
      const cell = row.cells[0];
      if (cell) cell.textContent = `No hay resultados para “${input.value.trim()}”.`;
    } else if (noMatchRow) {
      noMatchRow.hidden = true;
    }
    updateCount(visible);
  }

  input.addEventListener('input', applyFilter);
  input.addEventListener('search', applyFilter);
  applyFilter();
});

/* ------------------------ 9. Venta y recepción -------------------------- */
const saleForm = document.getElementById('sale-form');
if (saleForm) {
  const rows = document.getElementById('sale-rows');
  const location = saleForm.querySelector('[name=locationId]');
  const availabilityButton = document.getElementById('check-availability');
  const firstRow = rows?.querySelector('.sale-row');
  const firstSelect = firstRow?.querySelector('.sale-product-select');
  // Catálogo completo que renderizó el servidor: se clona para filtrar sin perder opciones.
  const productOptions = firstSelect ? [...firstSelect.options].map(option => option.cloneNode(true)) : [];
  const placeholderOption = productOptions.find(option => !option.value) || null;
  const catalogOptions = productOptions.filter(option => option.value);
  const realLocations = location ? [...location.options].filter(option => option.value) : [];
  let nextRow = 2;

  function renumberRow(row, number) {
    const product = row.querySelector('.sale-product-select');
    const quantity = row.querySelector('.sale-quantity');
    const productLabel = row.querySelector('.sale-product label');
    const quantityLabel = quantity?.previousElementSibling;
    const hint = row.querySelector('.quantity-hint');
    const productError = row.querySelector('.field__error[id^="sale-product-"]');
    const quantityError = row.querySelector('.field__error[id^="sale-quantity-"]');
    if (product) {
      product.id = `sale-product-${number}`;
      product.setAttribute('aria-describedby', `sale-product-${number}-error`);
    }
    if (productError) productError.id = `sale-product-${number}-error`;
    if (productLabel) productLabel.htmlFor = `sale-product-${number}`;
    if (quantity) {
      quantity.id = `sale-quantity-${number}`;
      quantity.setAttribute('aria-describedby', `sale-quantity-${number}-hint sale-quantity-${number}-error`);
    }
    if (quantityLabel && quantityLabel.tagName === 'LABEL') quantityLabel.htmlFor = `sale-quantity-${number}`;
    if (hint) hint.id = `sale-quantity-${number}-hint`;
    if (quantityError) quantityError.id = `sale-quantity-${number}-error`;
    const remove = row.querySelector('.remove-row');
    if (remove) remove.setAttribute('aria-label', `Quitar el producto ${number}`);
  }

  /* Reconstruye un selector con las opciones que coinciden con la búsqueda. */
  function fillProducts(select, query, selectedValue) {
    if (!select) return;
    const options = placeholderOption ? [placeholderOption.cloneNode(true)] : [];
    catalogOptions.forEach(option => {
      const searchable = `${option.textContent} ${option.dataset.sku || ''}`;
      if (!query || norm(searchable).includes(query)) options.push(option.cloneNode(true));
    });
    select.replaceChildren(...options);
    select.value = selectedValue && options.some(option => option.value === selectedValue) ? selectedValue : '';
  }

  function filterRow(row) {
    const select = row.querySelector('.sale-product-select');
    if (!select) return;
    const filter = row.querySelector('.sale-product-filter');
    fillProducts(select, norm(filter?.value || ''), select.value);
    update();
  }

  function update() {
    if (!rows) return;
    let total = 0n;
    const grouped = new Map();
    rows.querySelectorAll('.sale-row').forEach(row => {
      const select = row.querySelector('select');
      const selected = select?.selectedOptions?.[0];
      const input = row.querySelector('.sale-quantity');
      if (!input) return;
      const isUnit = selected?.dataset.unit === 'unidad';
      input.step = isUnit ? '1' : '0.001';
      input.min = input.step;
      if (input.previousElementSibling && input.previousElementSibling.tagName === 'LABEL') {
        input.previousElementSibling.textContent = selected?.dataset.unit === 'unidad' ? 'Cantidad (unidades)' : selected?.dataset.unit === 'kg' ? 'Cantidad (kilos)' : 'Cantidad';
      }
      const hint = row.querySelector('.quantity-hint');
      if (hint) hint.textContent = selected?.dataset.unit === 'kg' ? '250 gramos = 0,250 kilos' : '';
      const price = BigInt(selected?.dataset.price || 0);
      const qty = BigInt(Math.max(0, Math.round(Number(input.value || 0) * 1000)));
      const subtotal = (price * qty + 500n) / 1000n;
      const subtotalNode = row.querySelector('.sale-subtotal');
      if (subtotalNode) subtotalNode.textContent = clp(subtotal);
      const key = selected?.value || '';
      const group = grouped.get(key) || { price, qty: 0n };
      group.qty += qty;
      grouped.set(key, group);
      const remove = row.querySelector('.remove-row');
      if (remove) remove.disabled = rows.children.length === 1;
    });
    grouped.forEach(group => { total += (group.price * group.qty + 500n) / 1000n; });
    const totalNode = document.getElementById('sale-total');
    if (totalNode) totalNode.textContent = clp(total);
  }

  function bind(row) {
    row.querySelector('select')?.addEventListener('change', update);
    row.querySelector('.sale-quantity')?.addEventListener('input', update);
    row.querySelector('.sale-product-filter')?.addEventListener('input', () => filterRow(row));
    row.querySelector('.remove-row')?.addEventListener('click', () => {
      if (rows.children.length > 1) row.remove();
      update();
    });
  }

  if (rows?.firstElementChild) bind(rows.firstElementChild);
  document.getElementById('add-sale-row')?.addEventListener('click', () => {
    if (!rows || rows.children.length >= 50 || !rows.firstElementChild) return;
    const row = rows.firstElementChild.cloneNode(true);
    const select = row.querySelector('select');
    if (select) fillProducts(select, '', '');
    const filter = row.querySelector('.sale-product-filter');
    if (filter) filter.value = '';
    const quantity = row.querySelector('.sale-quantity');
    if (quantity) quantity.value = '1';
    row.querySelectorAll('.field__error').forEach(error => { error.textContent = ''; delete error.dataset.clientError; });
    row.querySelectorAll('[aria-invalid]').forEach(field => field.removeAttribute('aria-invalid'));
    const hint = row.querySelector('.quantity-hint');
    if (hint) hint.textContent = '';
    renumberRow(row, nextRow);
    nextRow += 1;
    rows.append(row);
    bind(row);
    update();
    select?.focus();
  });

  // Con JavaScript, cambiar el lugar o pulsar el botón navega con un GET limpio
  // (?locationId=...) para no exponer _csrf ni saleToken en la URL; si hay líneas
  // cargadas se confirma antes porque la recarga las descarta. Sin JS el botón GET
  // sigue funcionando como fallback.
  let lugarPrevio = '';
  if (location && availabilityButton) {
    const recargarPorUbicacion = () => {
      const base = availabilityButton.getAttribute('formaction') || '/ventas/nueva';
      const destino = location.value ? `${base}?locationId=${encodeURIComponent(location.value)}` : base;
      window.location.assign(destino);
    };
    availabilityButton.addEventListener('click', event => {
      event.preventDefault();
      recargarPorUbicacion();
    });
    location.addEventListener('change', async () => {
      const hayLineas = [...saleForm.querySelectorAll('.sale-product-select')]
        .some(select => select.value);
      if (hayLineas) {
        const hayDialogo = !!document.getElementById('confirm-dialog')?.showModal;
        const aceptado = hayDialogo
          ? await window.confirmar({
              title: 'Cambiar de lugar',
              message: 'Se perderán las líneas cargadas. ¿Cambiar de lugar?',
              confirmLabel: 'Cambiar',
              danger: false
            })
          : window.confirm('Se perderán las líneas cargadas. ¿Cambiar de lugar?');
        if (!aceptado) {
          location.value = lugarPrevio;
          return;
        }
      }
      lugarPrevio = location.value;
      recargarPorUbicacion();
    });
  }
  if (location && !location.value && realLocations.length === 1) location.value = realLocations[0].value;
  if (location) lugarPrevio = location.value;
  update();
}

const receiptProduct = document.getElementById('productId');
if (receiptProduct) {
  const amount = document.getElementById('quantity');
  const updateUnit = () => {
    if (!amount) return;
    amount.step = receiptProduct.selectedOptions[0]?.dataset.unit === 'unidad' ? '1' : '0.001';
    amount.min = amount.step;
  };
  receiptProduct.addEventListener('change', updateUnit);
  updateUnit();
}

/* Año actual del pie, si alguna vista lo necesita en el futuro. */
document.documentElement.dataset.ready = 'true';

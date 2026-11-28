# 0003 · FEFO y stock por lote

- **Estado:** aceptado
- **Fecha:** 2026-11-28
- **Decisores:** equipo de Emporio
- **Ámbito:** modelo de inventario y reglas de venta

## Contexto y problema

El Emporio vende frutos secos, quesos y productos con vencimiento. La mercadería llega en lotes de proveedores distintos, con fecha de recepción, costo y calidad; una parte puede quedar retenida y otra puede estar vencida. El negocio necesita rotar primero lo que vence antes (FEFO, *First Expired, First Out*) y, al mismo tiempo, saber exactamente de qué lote salió cada unidad vendida.

Un modelo de “stock por producto” con un único número no alcanza: no permite distinguir vencimientos, calidades, costos ni ubicaciones, y hace imposible reconstruir una venta o justificar una merma. El problema es definir la unidad de stock y la regla de consumo sin volver inmanejable la operación diaria.

## Opciones consideradas

1. **Stock agregado por producto.** Simple, pero pierde trazabilidad, vencimiento y costo; obliga a inventar una capa de lotes después.
2. **FIFO por fecha de recepción.** Rota lo más antiguo, no lo que vence antes; no sirve para productos perecederos.
3. **Selección manual de lote en cada venta.** Da control, pero traslada al vendedor una decisión que el sistema puede tomar y aumenta el riesgo de error.
4. **Stock por lote con FEFO automático dentro de la ubicación elegida.** Cada fila de `lots` es una existencia física con producto, ubicación, proveedor, cantidad, costo, recepción, vencimiento y calidad. La venta elige los lotes disponibles por vencimiento.

## Factores de decisión

- Rotar primero lo que vence antes, sin depender del criterio del vendedor.
- Poder explicar de qué lote salió cada línea de una venta.
- Distinguir stock físico, disponible, retenido y vencido.
- Soportar varias ubicaciones y traslados sin perder el lote.
- Mantener el total de la venta exacto aunque se reparta entre lotes.

## Pros y contras de las opciones

| Opción | Ventajas | Costos |
| --- | --- | --- |
| Stock agregado | Modelo mínimo y consultas simples | Sin trazabilidad, vencimiento ni costo real |
| FIFO por recepción | Fácil de calcular | No rota por vencimiento |
| Selección manual | Control total del vendedor | Error humano y más pasos en la venta |
| Lotes + FEFO automático | Rotación y trazabilidad correctas | Más filas y lógica de reparto |

## Decisión

Se adopta **stock por lote y consumo FEFO**. Un lote es vendible si tiene cantidad mayor que cero, calidad `APTO`, no está vencido y está en la ubicación seleccionada; un lote que vence hoy todavía se puede vender. Los lotes sin vencimiento se ordenan al final. El orden es: `expires_on` ascendente, luego `received_on` y luego `id`.

Cuando una venta no cabe en un lote, se reparte en varias `SaleLine`, una por lote consumido. Cada línea guarda cantidad, precio unitario y subtotal como foto histórica. El total de la venta se redondea una vez por producto (`HALF_UP`); los tramos usan `DOWN` y el último recibe el residuo, de modo que la suma de subtotales coincide con el total.

Un traslado no mueve la fila: crea un lote nuevo en la ubicación destino con el mismo código, vencimiento, costo y proveedor, y descuenta la cantidad del origen. Así cada ubicación conserva su propio stock y su trazabilidad. La anulación repone cada línea al lote original, aunque el lote haya cambiado de calidad o haya vencido después de la venta.

## Consecuencias

- **Positivas:** rotación correcta de perecederos; trazabilidad completa por lote, ubicación y proveedor; costo y valor de inventario calculables; la anulación puede restaurar exactamente lo vendido; el usuario no tiene que elegir lote.
- **Negativas:** más filas y más complejidad que un contador por producto; un lote puede dividirse en varias filas por traslado; la cantidad cero se conserva; no hay fusión automática de lotes; la consulta FEFO actual ordena en memoria y no usa aún el índice `ix_lot_fefo`.
- **Seguimiento:** mantener la regla cubierta por pruebas (FEFO, reparto, retenidos, vencidos, redondeo y anulación). Si se agregan devoluciones parciales o ajustes por lote, deben seguir dejando movimientos y no romper la suma de subtotales.

## Notas de implementación

- `available(l, today)` es la definición compartida de stock vendible; las consultas de lectura la reutilizan para no divergir.
- El orden usa `nullsLast` para los lotes sin vencimiento y desempata por recepción e id.
- La venta agrupa productos repetidos antes de bloquear y de repartir.
- El traslado no modifica el lote origen más allá de restar cantidad; el destino es una fila nueva.
- La anulación no elige FEFO: repone exactamente el lote que vendió cada línea.

## Referencias

- `Backend/src/main/resources/db/migration/V1__inventario.sql` (tablas `lots` y `sale_lines`).
- `Backend/src/main/java/cl/emporio/service/InventoryService.java` (`sell`, `available`, `transfer`, `cancelSale`).
- `Backend/src/main/java/cl/emporio/model/Lot.java`.
- `verification/src/test/java/cl/emporio/InventoryTest.java` (`fefoConsumesNearestExpiryAndRoundsOnce`, `heldAndExpiredStockCannotBeSoldAndExpiryTodayCan`).
- `docs/ARCHITECTURE.md`, secciones 3 y 4.1.

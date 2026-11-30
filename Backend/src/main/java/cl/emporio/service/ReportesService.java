package cl.emporio.service;

import cl.emporio.model.Location;
import cl.emporio.model.Lot;
import cl.emporio.model.Product;
import cl.emporio.model.Sale;
import cl.emporio.model.SaleLine;
import cl.emporio.repository.LocationRepository;
import cl.emporio.repository.LotRepository;
import cl.emporio.repository.SaleLineRepository;
import cl.emporio.repository.SaleRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Reportes ejecutivos y conciliación del Emporio.
 *
 * <p>Es una clase nueva y autocontenida: no modifica {@code InventoryService} ni los
 * repositorios existentes. Solo lee datos a través de los métodos públicos ya
 * disponibles y devuelve registros inmutables, de modo que las plantillas puedan
 * renderizarlos sin depender de entidades JPA cargadas de forma perezosa
 * ({@code spring.jpa.open-in-view=false}).</p>
 *
 * <p>Los importes se exponen siempre en <strong>centavos de CLP</strong> ({@code long})
 * para conservar la exactitud del dinero, y se agrega una vista en pesos con dos
 * decimales para la interfaz.</p>
 */
@Service
@Transactional(readOnly = true)
public class ReportesService {

    /** Ventanas (en días) usadas para agrupar los lotes próximos a vencer. */
    public static final List<Integer> VENTANAS_VENCIMIENTO = List.of(7, 15, 30);

    /** Cantidad máxima de productos que se muestran en el ranking de ventas. */
    private static final int MAX_PRINCIPALES = 5;

    /**
     * Caracteres con los que una hoja de cálculo puede interpretar una celda como
     * fórmula. La exportación los neutraliza anteponiendo un apóstrofo.
     */
    private static final String INICIOS_PELIGROSOS = "=+-@\t\r";

    private final SaleRepository sales;
    private final SaleLineRepository lines;
    private final LotRepository lots;
    private final LocationRepository locations;
    private final BusinessClock clock;

    public ReportesService(SaleRepository sales, SaleLineRepository lines, LotRepository lots,
                           LocationRepository locations, BusinessClock clock) {
        this.sales = sales;
        this.lines = lines;
        this.lots = lots;
        this.locations = locations;
        this.clock = clock;
    }

    /**
     * Reporte completo para el período indicado. Si las fechas vienen nulas se usa
     * la ventana por defecto de los últimos 30 días terminando hoy; si están
     * invertidas se intercambian para no dejar el reporte vacío por un error de tipeo.
     */
    public ReporteEjecutivo generar(LocalDate desde, LocalDate hasta) {
        LocalDate hastaFinal = hasta == null ? clock.today() : hasta;
        LocalDate desdeFinal = desde == null ? hastaFinal.minusDays(29) : desde;
        if (desdeFinal.isAfter(hastaFinal)) {
            LocalDate intercambio = desdeFinal;
            desdeFinal = hastaFinal;
            hastaFinal = intercambio;
        }
        return new ReporteEjecutivo(desdeFinal, hastaFinal, resumenVentas(desdeFinal, hastaFinal),
            valoracionInventario(), vencimientos(), conciliar(), clock.now());
    }

    // ------------------------------------------------------------ ventas

    /**
     * Resumen del período: cantidad de ventas válidas, ingreso total y los productos
     * más vendidos (por cantidad y, en empate, por ingreso), con su costo estimado
     * y el margen resultante.
     *
     * <p>El período se resuelve completo en SQL ({@code desde} inclusivo y
     * {@code hasta} inclusivo por día) y las líneas se cargan en una sola consulta
     * batch: el resumen hace como máximo dos consultas por render, sin importar
     * cuántas ventas tenga el período.</p>
     */
    public ResumenVentas resumenVentas(LocalDate desde, LocalDate hasta) {
        List<Sale> ventas = sales.ventasDelPeriodo(desde.atStartOfDay(), inicioDelDiaSiguiente(hasta));
        if (ventas.isEmpty()) {
            return new ResumenVentas(desde, hasta, 0L, 0L, List.of());
        }

        // Una sola consulta para las líneas de todas las ventas del período; se
        // agrupan por venta para conservar el orden de aparición de cada producto y,
        // con él, el desempate estable del ranking.
        Map<Long, List<SaleLine>> lineasPorVenta = lines
            .findBySaleIdInOrderByIdAsc(ventas.stream().map(venta -> venta.id).toList())
            .stream()
            .collect(Collectors.groupingBy(linea -> linea.sale.id, LinkedHashMap::new,
                Collectors.toList()));

        BigDecimal ingresoTotal = BigDecimal.ZERO;
        Map<Long, AcumuladoProducto> acumulados = new LinkedHashMap<>();
        for (Sale venta : ventas) {
            ingresoTotal = ingresoTotal.add(venta.total);
            for (SaleLine linea : lineasPorVenta.getOrDefault(venta.id, List.of())) {
                Lot lote = desproxificar(linea.lot);
                Product producto = desproxificar(lote.product);
                AcumuladoProducto acumulado = acumulados.computeIfAbsent(producto.id,
                    id -> new AcumuladoProducto(producto));
                acumulado.cantidad = acumulado.cantidad.add(linea.quantity);
                acumulado.ingreso = acumulado.ingreso.add(linea.subtotal);
                // El costo del lote es inmutable en la aplicación (no hay endpoint que lo
                // cambie), así que se usa el valor original de la línea sin snapshot extra.
                acumulado.costo = acumulado.costo.add(linea.quantity.multiply(lote.unitCost));
            }
        }

        List<AcumuladoProducto> principales = new ArrayList<>(acumulados.values());
        principales.sort((a, b) -> {
            int comparacion = b.cantidad.compareTo(a.cantidad);
            if (comparacion != 0) return comparacion;
            comparacion = b.ingreso.compareTo(a.ingreso);
            if (comparacion != 0) return comparacion;
            return a.producto.name.compareToIgnoreCase(b.producto.name);
        });

        List<ProductoVendido> top = principales.stream()
            .limit(MAX_PRINCIPALES)
            .map(a -> {
                long ingresoCents = centavos(a.ingreso);
                long costoCents = centavos(a.costo);
                return new ProductoVendido(a.producto.sku, a.producto.name, a.producto.unit,
                    a.cantidad, ingresoCents, costoCents, ingresoCents - costoCents);
            })
            .toList();
        return new ResumenVentas(desde, hasta, ventas.size(), centavos(ingresoTotal), top);
    }

    // -------------------------------------------------------- inventario

    /**
     * Valorización por ubicación. Las unidades vendibles excluyen lotes retenidos,
     * vencidos o sin stock; el resto del inventario físico queda informado aparte
     * para que la diferencia se vea en el reporte.
     */
    public InventarioValorado valoracionInventario() {
        LocalDate hoy = clock.today();
        Map<Long, AcumuladoUbicacion> porUbicacion = new LinkedHashMap<>();
        for (Location ubicacion : locations.findAllByOrderByNameAsc()) {
            Location real = desproxificar(ubicacion);
            porUbicacion.put(real.id, new AcumuladoUbicacion(real.name));
        }

        for (Lot lote : lots.findByQuantityGreaterThanOrderByIdDesc(BigDecimal.ZERO)) {
            Location ubicacionLote = desproxificar(lote.location);
            Product productoLote = desproxificar(lote.product);
            AcumuladoUbicacion acumulado = porUbicacion.computeIfAbsent(ubicacionLote.id,
                id -> new AcumuladoUbicacion(ubicacionLote.name));
            acumulado.lotes++;
            acumulado.productos.add(productoLote.id);
            BigDecimal cantidad = lote.quantity == null ? BigDecimal.ZERO : lote.quantity;
            BigDecimal valor = cantidad.multiply(lote.unitCost);
            acumulado.fisicas = acumulado.fisicas.add(cantidad);
            acumulado.valorFisico = acumulado.valorFisico.add(valor);
            if (esVendible(lote, hoy)) {
                acumulado.vendibles = acumulado.vendibles.add(cantidad);
                acumulado.valorVendible = acumulado.valorVendible.add(valor);
            }
        }

        List<ValorUbicacion> filas = new ArrayList<>(porUbicacion.size());
        BigDecimal vendibles = BigDecimal.ZERO;
        BigDecimal fisicas = BigDecimal.ZERO;
        BigDecimal valorVendible = BigDecimal.ZERO;
        BigDecimal valorFisico = BigDecimal.ZERO;
        for (AcumuladoUbicacion acumulado : porUbicacion.values()) {
            filas.add(new ValorUbicacion(acumulado.nombre, acumulado.lotes, acumulado.productos.size(),
                acumulado.vendibles, acumulado.fisicas, centavos(acumulado.valorVendible),
                centavos(acumulado.valorFisico)));
            vendibles = vendibles.add(acumulado.vendibles);
            fisicas = fisicas.add(acumulado.fisicas);
            valorVendible = valorVendible.add(acumulado.valorVendible);
            valorFisico = valorFisico.add(acumulado.valorFisico);
        }
        filas.sort(Comparator.comparing(ValorUbicacion::ubicacion, String.CASE_INSENSITIVE_ORDER));
        return new InventarioValorado(filas, vendibles, fisicas, centavos(valorVendible),
            centavos(valorFisico));
    }

    // ------------------------------------------------------- vencimientos

    /**
     * Lotes con existencias que vencen dentro de los próximos 30 días, agrupados
     * en ventanas excluyentes de 0–7, 8–15 y 16–30 días. Los lotes sin fecha o ya
     * vencidos no entran en estas ventanas: los vencidos tienen su propia alerta.
     */
    public List<VentanaVencimiento> vencimientos() {
        LocalDate hoy = clock.today();
        List<Lot> candidatos = lots.findByQuantityGreaterThanOrderByIdDesc(BigDecimal.ZERO).stream()
            .filter(lote -> lote.expiresOn != null && !lote.expiresOn.isBefore(hoy))
            .sorted(Comparator.comparing((Lot lote) -> lote.expiresOn)
                .thenComparing(lote -> lote.code, String.CASE_INSENSITIVE_ORDER))
            .toList();

        List<VentanaVencimiento> ventanas = new ArrayList<>(VENTANAS_VENCIMIENTO.size());
        long desdeDia = 0;
        for (int limite : VENTANAS_VENCIMIENTO) {
            long inferior = desdeDia;
            long superior = limite;
            List<LotePorVencer> lotesVentana = candidatos.stream()
                .filter(lote -> {
                    long dias = ChronoUnit.DAYS.between(hoy, lote.expiresOn);
                    return dias >= inferior && dias <= superior;
                })
                .map(lote -> {
                    Product producto = desproxificar(lote.product);
                    Location ubicacion = desproxificar(lote.location);
                    return new LotePorVencer(lote.id, producto.id, producto.name, producto.sku,
                        producto.unit, lote.code, ubicacion.name, lote.quality, lote.quantity,
                        lote.expiresOn, ChronoUnit.DAYS.between(hoy, lote.expiresOn));
                })
                .toList();
            ventanas.add(new VentanaVencimiento(etiquetaVentana(limite), limite, lotesVentana));
            desdeDia = limite + 1L;
        }
        return List.copyOf(ventanas);
    }

    private static String etiquetaVentana(int limite) {
        return switch (limite) {
            case 7 -> "Próximos 7 días";
            case 15 -> "Entre 8 y 15 días";
            default -> "Entre 16 y 30 días";
        };
    }

    // ------------------------------------------------------- conciliación

    /**
     * Invariante de consistencia: para cada lote, la suma firmada de sus movimientos
     * (entradas, ventas, traslados, ajustes y anulaciones) debe ser igual a
     * {@code lot.quantity}. Devuelve los lotes revisados y el detalle de los que no
     * cuadran, sin corregir nada: la decisión es del encargado.
     *
     * <p>La comparación se resuelve con la misma consulta agregada que usa la API
     * ({@link LotRepository#conciliacionPorLote()}): una fila por lote con
     * {@code sum(movements.quantity)} y su conteo. Así el reporte no carga el
     * historial completo ni resuelve asociaciones EAGER, y el costo no crece con
     * la cantidad de movimientos.</p>
     */
    public Conciliacion conciliar() {
        List<Object[]> filas = lots.conciliacionPorLote();
        List<DiscrepanciaLote> discrepancias = new ArrayList<>();
        BigDecimal diferenciaAbsoluta = BigDecimal.ZERO;
        long movimientosRevisados = 0L;
        for (Object[] fila : filas) {
            long movimientos = numero(fila[7]);
            movimientosRevisados += movimientos;
            BigDecimal registrado = decimal(fila[5]);
            BigDecimal suma = decimal(fila[6]);
            BigDecimal diferencia = registrado.subtract(suma);
            if (diferencia.signum() != 0) {
                discrepancias.add(new DiscrepanciaLote(numero(fila[0]), (String) fila[1],
                    (String) fila[3], (String) fila[4], registrado, suma, diferencia,
                    Math.toIntExact(movimientos)));
                diferenciaAbsoluta = diferenciaAbsoluta.add(diferencia.abs());
            }
        }
        // La consulta entrega los lotes de id descendente; este orden estable
        // conserva el desempate anterior entre diferencias de igual magnitud.
        discrepancias.sort(Comparator.comparing(DiscrepanciaLote::diferencia,
            Comparator.comparing((BigDecimal valor) -> valor.abs()).reversed()));
        return new Conciliacion(filas.size(), movimientosRevisados, discrepancias,
            diferenciaAbsoluta);
    }

    // ------------------------------------------------------------- CSV

    /**
     * Formatea una celda CSV. Además de entrecomillar y duplicar las comillas
     * internas, neutraliza la inyección de fórmulas: si la celda empieza (ignorando
     * espacios) por {@code =}, {@code +}, {@code -}, {@code @}, tabulador o retorno
     * de carro, antepone un apóstrofo para que la hoja de cálculo la trate como texto.
     */
    public static String csv(String valor) {
        String texto = valor == null ? "" : valor;
        String sinEspacios = texto.stripLeading();
        if (!sinEspacios.isEmpty() && INICIOS_PELIGROSOS.indexOf(sinEspacios.charAt(0)) >= 0) {
            texto = "'" + texto;
        }
        return "\"" + texto.replace("\"", "\"\"") + "\"";
    }

    /** Exporta el reporte completo en CSV (separador {@code ;}, fin de línea CRLF). */
    public String exportarCsv(ReporteEjecutivo reporte) {
        StringBuilder out = new StringBuilder(4096);
        fila(out, "Reporte ejecutivo Emporio", "Generado", reporte.generadoEn().toString());
        fila(out, "Período", "Desde", reporte.desde().toString(), "Hasta", reporte.hasta().toString());
        out.append("\r\n");

        fila(out, "Resumen de ventas");
        fila(out, "Ventas registradas", Long.toString(reporte.ventas().cantidadVentas()));
        fila(out, "Ingreso total (CLP)", plano(reporte.ventas().ingresoTotalClp()));
        fila(out, "Ingreso total (centavos CLP)", Long.toString(reporte.ventas().ingresoTotalCents()));
        fila(out, "Producto", "SKU", "Unidad", "Cantidad vendida", "Ingreso (CLP)",
            "Ingreso (centavos)", "Costo estimado (CLP)", "Costo estimado (centavos)",
            "Margen (CLP)", "Margen (centavos)");
        if (reporte.ventas().principales().isEmpty()) {
            fila(out, "Sin ventas registradas en el período");
        } else {
            for (ProductoVendido producto : reporte.ventas().principales()) {
                fila(out, producto.nombre(), producto.sku(), producto.unidad(),
                    plano(producto.cantidad()), plano(producto.ingresoClp()),
                    Long.toString(producto.ingresoCents()), plano(producto.costoClp()),
                    Long.toString(producto.costoCents()), plano(producto.margenClp()),
                    Long.toString(producto.margenCents()));
            }
        }
        out.append("\r\n");

        fila(out, "Valorización de inventario");
        fila(out, "Ubicación", "Lotes", "Productos", "Unidades vendibles", "Unidades físicas",
            "Valor vendible (CLP)", "Valor vendible (centavos)",
            "Valor físico (CLP)", "Valor físico (centavos)");
        for (ValorUbicacion ubicacion : reporte.inventario().ubicaciones()) {
            fila(out, ubicacion.ubicacion(), Integer.toString(ubicacion.lotes()),
                Integer.toString(ubicacion.productos()), plano(ubicacion.unidadesVendibles()),
                plano(ubicacion.unidadesFisicas()), plano(ubicacion.valorVendibleClp()),
                Long.toString(ubicacion.valorVendibleCents()), plano(ubicacion.valorFisicoClp()),
                Long.toString(ubicacion.valorFisicoCents()));
        }
        fila(out, "TOTAL", "", "", plano(reporte.inventario().unidadesVendibles()),
            plano(reporte.inventario().unidadesFisicas()),
            plano(reporte.inventario().valorVendibleClp()),
            Long.toString(reporte.inventario().valorVendibleCents()),
            plano(reporte.inventario().valorFisicoClp()),
            Long.toString(reporte.inventario().valorFisicoCents()));
        out.append("\r\n");

        fila(out, "Vencimientos próximos");
        fila(out, "Ventana", "Producto", "SKU", "Lote", "Ubicación", "Calidad",
            "Cantidad", "Unidad", "Vence", "Días para vencer");
        for (VentanaVencimiento ventana : reporte.vencimientos()) {
            if (ventana.lotes().isEmpty()) {
                fila(out, ventana.etiqueta(), "Sin lotes en esta ventana");
                continue;
            }
            for (LotePorVencer lote : ventana.lotes()) {
                fila(out, ventana.etiqueta(), lote.producto(), lote.sku(), lote.codigo(),
                    lote.ubicacion(), lote.calidad(), plano(lote.cantidad()), lote.unidad(),
                    lote.vence().toString(), Long.toString(lote.diasParaVencer()));
            }
        }
        out.append("\r\n");

        fila(out, "Conciliación lote vs movimientos");
        fila(out, "Lotes revisados", Integer.toString(reporte.conciliacion().lotesRevisados()));
        fila(out, "Lotes consistentes", Integer.toString(reporte.conciliacion().lotesConsistentes()));
        fila(out, "Movimientos revisados", Long.toString(reporte.conciliacion().movimientosRevisados()));
        fila(out, "Discrepancias", Integer.toString(reporte.conciliacion().cantidadDiscrepancias()));
        fila(out, "Diferencia total absoluta", plano(reporte.conciliacion().diferenciaTotalAbsoluta()));
        fila(out, "Lote", "Producto", "Ubicación", "Stock registrado", "Suma de movimientos",
            "Diferencia", "Movimientos");
        if (reporte.conciliacion().consistente()) {
            fila(out, "Todos los lotes concilian con sus movimientos");
        } else {
            for (DiscrepanciaLote discrepancia : reporte.conciliacion().discrepancias()) {
                fila(out, discrepancia.codigo(), discrepancia.producto(), discrepancia.ubicacion(),
                    plano(discrepancia.cantidadLote()), plano(discrepancia.sumaMovimientos()),
                    plano(discrepancia.diferencia()), Integer.toString(discrepancia.movimientos()));
            }
        }
        return out.toString();
    }

    private static void fila(StringBuilder out, String... celdas) {
        for (int i = 0; i < celdas.length; i++) {
            if (i > 0) out.append(';');
            out.append(csv(celdas[i]));
        }
        out.append("\r\n");
    }

    // --------------------------------------------------------- auxiliares

    /**
     * Devuelve la entidad real detrás de un proxy de Hibernate. Los informes leen
     * campos públicos de las entidades y un proxy sin desproxificar expone sus
     * campos nulos aunque el objeto esté inicializado; además fuerza la carga
     * dentro de la transacción de solo lectura del reporte.
     */
    @SuppressWarnings("unchecked")
    private static <T> T desproxificar(T valor) {
        return valor == null ? null : (T) org.hibernate.Hibernate.unproxy(valor);
    }

    private static boolean esVendible(Lot lote, LocalDate hoy) {
        return lote.quantity != null && lote.quantity.signum() > 0
            && "APTO".equals(lote.quality)
            && (lote.expiresOn == null || !lote.expiresOn.isBefore(hoy));
    }

    /** Inicio del día siguiente a {@code hasta}, exclusivo, para el filtro SQL. */
    private static LocalDateTime inicioDelDiaSiguiente(LocalDate hasta) {
        return hasta.equals(LocalDate.MAX) ? LocalDateTime.MAX : hasta.plusDays(1).atStartOfDay();
    }

    private static long centavos(BigDecimal pesos) {
        return pesos == null ? 0L
            : pesos.movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    private static String plano(BigDecimal valor) {
        return valor == null ? "0" : valor.stripTrailingZeros().toPlainString();
    }

    /**
     * Normaliza un agregado numérico de la consulta de conciliación a
     * {@link BigDecimal}; {@code sum} llega nulo cuando el lote no tiene movimientos.
     */
    private static BigDecimal decimal(Object valor) {
        if (valor == null) return BigDecimal.ZERO;
        if (valor instanceof BigDecimal decimal) return decimal;
        return new BigDecimal(valor.toString());
    }

    private static long numero(Object valor) {
        return valor == null ? 0L : ((Number) valor).longValue();
    }

    private static final class AcumuladoProducto {
        private final Product producto;
        private BigDecimal cantidad = BigDecimal.ZERO;
        private BigDecimal ingreso = BigDecimal.ZERO;
        private BigDecimal costo = BigDecimal.ZERO;

        private AcumuladoProducto(Product producto) {
            this.producto = producto;
        }
    }

    private static final class AcumuladoUbicacion {
        private final String nombre;
        private final Set<Long> productos = new HashSet<>();
        private int lotes;
        private BigDecimal vendibles = BigDecimal.ZERO;
        private BigDecimal fisicas = BigDecimal.ZERO;
        private BigDecimal valorVendible = BigDecimal.ZERO;
        private BigDecimal valorFisico = BigDecimal.ZERO;

        private AcumuladoUbicacion(String nombre) {
            this.nombre = nombre;
        }
    }

    // ----------------------------------------------------------- registros

    /** Reporte completo listo para la plantilla y la exportación. */
    public record ReporteEjecutivo(LocalDate desde, LocalDate hasta, ResumenVentas ventas,
                                   InventarioValorado inventario, List<VentanaVencimiento> vencimientos,
                                   Conciliacion conciliacion, LocalDateTime generadoEn) {
        public ReporteEjecutivo {
            vencimientos = vencimientos == null ? List.of() : List.copyOf(vencimientos);
        }
    }

    /** Ventas válidas del período y ranking de productos. */
    public record ResumenVentas(LocalDate desde, LocalDate hasta, long cantidadVentas,
                                long ingresoTotalCents, List<ProductoVendido> principales) {
        public ResumenVentas {
            principales = principales == null ? List.of() : List.copyOf(principales);
        }

        public BigDecimal ingresoTotalClp() {
            return BigDecimal.valueOf(ingresoTotalCents, 2);
        }
    }

    /**
     * Producto del ranking de ventas con su rentabilidad estimada.
     *
     * <p>{@code costoCents} es la suma de {@code cantidad × unitCost} del lote original
     * de cada línea vendida y {@code margenCents} es {@code ingresoCents - costoCents};
     * por construcción ambos suman el ingreso del producto.</p>
     */
    public record ProductoVendido(String sku, String nombre, String unidad, BigDecimal cantidad,
                                  long ingresoCents, long costoCents, long margenCents) {
        public BigDecimal ingresoClp() {
            return BigDecimal.valueOf(ingresoCents, 2);
        }

        public BigDecimal costoClp() {
            return BigDecimal.valueOf(costoCents, 2);
        }

        public BigDecimal margenClp() {
            return BigDecimal.valueOf(margenCents, 2);
        }
    }

    /** Valorización del inventario con totales del negocio. */
    public record InventarioValorado(List<ValorUbicacion> ubicaciones, BigDecimal unidadesVendibles,
                                     BigDecimal unidadesFisicas, long valorVendibleCents,
                                     long valorFisicoCents) {
        public InventarioValorado {
            ubicaciones = ubicaciones == null ? List.of() : List.copyOf(ubicaciones);
            unidadesVendibles = unidadesVendibles == null ? BigDecimal.ZERO : unidadesVendibles;
            unidadesFisicas = unidadesFisicas == null ? BigDecimal.ZERO : unidadesFisicas;
        }

        public BigDecimal valorVendibleClp() {
            return BigDecimal.valueOf(valorVendibleCents, 2);
        }

        public BigDecimal valorFisicoClp() {
            return BigDecimal.valueOf(valorFisicoCents, 2);
        }
    }

    /** Una ubicación dentro de la valorización. */
    public record ValorUbicacion(String ubicacion, int lotes, int productos,
                                 BigDecimal unidadesVendibles, BigDecimal unidadesFisicas,
                                 long valorVendibleCents, long valorFisicoCents) {
        public BigDecimal valorVendibleClp() {
            return BigDecimal.valueOf(valorVendibleCents, 2);
        }

        public BigDecimal valorFisicoClp() {
            return BigDecimal.valueOf(valorFisicoCents, 2);
        }
    }

    /** Lotes agrupados por una ventana de vencimiento. */
    public record VentanaVencimiento(String etiqueta, int hastaDias, List<LotePorVencer> lotes) {
        public VentanaVencimiento {
            lotes = lotes == null ? List.of() : List.copyOf(lotes);
        }

        public int cantidadLotes() {
            return lotes.size();
        }
    }

    /** Lote próximo a vencer, sin referencias a entidades JPA. */
    public record LotePorVencer(Long loteId, Long productoId, String producto, String sku, String unidad,
                                String codigo, String ubicacion, String calidad, BigDecimal cantidad,
                                LocalDate vence, long diasParaVencer) {
    }

    /** Resultado de la conciliación lote vs movimientos. */
    public record Conciliacion(int lotesRevisados, long movimientosRevisados,
                               List<DiscrepanciaLote> discrepancias,
                               BigDecimal diferenciaTotalAbsoluta) {
        public Conciliacion {
            discrepancias = discrepancias == null ? List.of() : List.copyOf(discrepancias);
            diferenciaTotalAbsoluta = diferenciaTotalAbsoluta == null
                ? BigDecimal.ZERO : diferenciaTotalAbsoluta;
        }

        public int lotesConsistentes() {
            return lotesRevisados - discrepancias.size();
        }

        public int cantidadDiscrepancias() {
            return discrepancias.size();
        }

        public boolean consistente() {
            return discrepancias.isEmpty();
        }
    }

    /** Lote cuya suma de movimientos no coincide con su cantidad registrada. */
    public record DiscrepanciaLote(Long loteId, String codigo, String producto, String ubicacion,
                                   BigDecimal cantidadLote, BigDecimal sumaMovimientos,
                                   BigDecimal diferencia, int movimientos) {
    }
}

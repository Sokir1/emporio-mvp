package cl.emporio.service;

import cl.emporio.model.*;
import cl.emporio.repository.*;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

@Service @Transactional(readOnly=true)
public class InventoryQueries {
    private final ProductRepository products;
    private final LotRepository lots;
    private final SaleRepository sales;
    private final MovementRepository movements;
    private final BusinessClock clock;

    public InventoryQueries(ProductRepository p,LotRepository l,SaleRepository s,MovementRepository m,BusinessClock c) {
        products=p; lots=l; sales=s; movements=m; clock=c;
    }

    /**
     * Página de resultados con metadatos listos para la vista. {@code page} es
     * 1-based para que la plantilla no tenga que convertir índices.
     */
    public record Pagina<T>(List<T> items,int page,int size,long total,int totalPages) {
        public Pagina {
            items = items == null ? List.of() : List.copyOf(items);
        }
        public boolean hayAnterior() { return page > 1; }
        public boolean haySiguiente() { return page < totalPages; }
        public int desde() { return items.isEmpty() ? 0 : (page - 1) * size + 1; }
        public int hasta() { return items.isEmpty() ? 0 : desde() + items.size() - 1; }

        public static <T> Pagina<T> de(Page<T> pagina) {
            return new Pagina<>(pagina.getContent(), pagina.getNumber() + 1, pagina.getSize(),
                pagina.getTotalElements(), Math.max(1, pagina.getTotalPages()));
        }
        /** Compatibilidad: una sola página con el listado completo anterior. */
        public static <T> Pagina<T> unica(List<T> items) {
            int total = items == null ? 0 : items.size();
            return new Pagina<>(items, 1, Math.max(1, total), total, 1);
        }
    }

    public record StockRow(Product product,BigDecimal physical,BigDecimal available,BigDecimal held,BigDecimal expired,String places,LocalDate nextExpiry) {
        public String status() { return available.signum()==0 ? "AGOTADO" : available.compareTo(product.minimumStock)<=0 ? "BAJO" : "NORMAL"; }
    }

    private record Resumen(BigDecimal physical,BigDecimal available,BigDecimal held,BigDecimal expired,LocalDate nextExpiry) {
        static final Resumen VACIO = new Resumen(BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO,null);
    }

    /** Catálogo completo (reporte CSV y métricas que necesitan todos los productos). */
    public List<StockRow> stock(String search,String category,String status) {
        return stock(search,category,status,null);
    }

    /**
     * Catálogo completo con los totales de stock calculados en la ubicación
     * indicada. {@code locationId} nulo conserva el comportamiento histórico
     * (suma de todas las ubicaciones); con valor, un producto que no tiene lotes
     * vendibles en esa ubicación queda con disponible cero.
     */
    public List<StockRow> stock(String search,String category,String status,Long locationId) {
        String q=normalizar(search);
        String cat=texto(category);
        boolean archivados=esArchivado(status);
        boolean sinFiltros=q.isEmpty() && cat.isEmpty() && texto(status).isEmpty();
        List<Product> encontrados=sinFiltros ? products.findByActiveTrue()
            : products.buscar(!archivados,cat,q,patron(q),archivados ? "" : estado(status),
                clock.today(),locationId,Pageable.unpaged()).getContent();
        List<Product> ordenados=new ArrayList<>(encontrados);
        ordenados.sort(Comparator.comparing(p -> p.name,String.CASE_INSENSITIVE_ORDER));
        return filasDeStock(ordenados,locationId);
    }

    /**
     * Productos activos con stock vendible en una ubicación concreta, ordenados
     * por nombre. Es la lista que ofrece el formulario de venta: filtrado por
     * ubicación y sin productos agotados, para que elegir un producto no termine
     * en un error de stock al confirmar.
     */
    public List<StockRow> vendiblesEn(Long locationId) {
        if (locationId==null) return List.of();
        return stock("","","",locationId).stream()
            .filter(r -> r.available().signum()>0)
            .toList();
    }

    /**
     * Productos paginados en la base de datos. Los totales de stock se calculan
     * con una consulta agregada para el lote de productos de la página.
     */
    public Pagina<StockRow> productos(int page,int size,String search,String category,String status) {
        return productos(page,size,search,category,status,null);
    }
    public Pagina<StockRow> productos(int page,int size,String search,String category,String status,String orden) {
        return productos(page,size,search,category,status,orden,null);
    }
    /**
     * Productos paginados en la base de datos. {@code locationId} opcional acota
     * los totales de stock a esa ubicación sin cambiar la forma de la respuesta.
     */
    public Pagina<StockRow> productos(int page,int size,String search,String category,String status,String orden,
            Long locationId) {
        String q=normalizar(search);
        String cat=texto(category);
        boolean archivados=esArchivado(status);
        boolean sinFiltros=q.isEmpty() && cat.isEmpty() && texto(status).isEmpty();
        PageRequest solicitud=PageRequest.of(indice(page),tamano(size),ordenProductos(orden));
        Page<Product> pagina=sinFiltros ? products.findByActiveTrue(solicitud)
            : products.buscar(!archivados,cat,q,patron(q),archivados ? "" : estado(status),
                clock.today(),locationId,solicitud);
        if (fueraDeRango(pagina)) {
            PageRequest ultima=solicitud.withPage(ultimaPagina(pagina));
            pagina=sinFiltros ? products.findByActiveTrue(ultima)
                : products.buscar(!archivados,cat,q,patron(q),archivados ? "" : estado(status),
                    clock.today(),locationId,ultima);
        }
        return new Pagina<>(filasDeStock(pagina.getContent(),locationId),pagina.getNumber()+1,
            pagina.getSize(),pagina.getTotalElements(),Math.max(1,pagina.getTotalPages()));
    }

    public Pagina<Sale> ventas(int page,int size) { return ventas(page,size,null); }
    public Pagina<Sale> ventas(int page,int size,String orden) {
        return ventas(page,size,"","","",null,null,orden);
    }

    /**
     * Ventas paginadas y filtradas en SQL. {@code search} busca por
     * responsable, medio de pago o número de venta; un texto compuesto solo de
     * dígitos se interpreta como número de venta exacto y no aplica la búsqueda
     * parcial sobre responsable/medio de pago (ver {@code SaleRepository#buscar}).
     * {@code desde}/{@code hasta} son fechas inclusivas (se convierten a un rango
     * semiabierto).
     */
    public Pagina<Sale> ventas(int page,int size,String search,String status,String payment,
            LocalDate desde,LocalDate hasta,String orden) {
        String q=normalizar(search);
        Long saleId=identificador(q);
        PageRequest solicitud=PageRequest.of(indice(page),tamano(size),ordenVentas(orden));
        Page<Sale> pagina=sales.buscar(saleId,q,patron(q),estadoVenta(status),pago(payment),
            inicioDia(desde),finDia(hasta),solicitud);
        if (fueraDeRango(pagina)) {
            pagina=sales.buscar(saleId,q,patron(q),estadoVenta(status),pago(payment),
                inicioDia(desde),finDia(hasta),solicitud.withPage(ultimaPagina(pagina)));
        }
        return Pagina.de(pagina);
    }

    public Pagina<Movement> movimientos(int page,int size,String search,String kind) {
        return movimientos(page,size,search,kind,null);
    }
    public Pagina<Movement> movimientos(int page,int size,String search,String kind,String orden) {
        return movimientos(page,size,search,kind,null,null,orden);
    }

    /**
     * Historial general paginado. Sin filtros usa dos fases (IDs de la página
     * y luego las filas con sus relaciones) para no ordenar todo el historial
     * con joins; con filtros la consulta se resuelve completamente en SQL.
     */
    public Pagina<Movement> movimientos(int page,int size,String search,String kind,
            LocalDate desde,LocalDate hasta,String orden) {
        String q=normalizar(search);
        String filtro=texto(kind).toUpperCase(Locale.ROOT);
        PageRequest solicitud=PageRequest.of(indice(page),tamano(size),ordenMovimientos(orden));
        if (q.isEmpty() && filtro.isEmpty() && desde==null && hasta==null) {
            Page<Long> ids=movements.findIds(solicitud);
            if (fueraDeRango(ids)) {
                ids=movements.findIds(solicitud.withPage(ultimaPagina(ids)));
            }
            if (ids.isEmpty()) {
                return new Pagina<>(List.of(),ids.getNumber()+1,ids.getSize(),ids.getTotalElements(),
                    Math.max(1,ids.getTotalPages()));
            }
            Map<Long,Movement> porId=new HashMap<>();
            for (Movement m:movements.findByIdIn(ids.getContent())) porId.put(m.id,m);
            List<Movement> items=new ArrayList<>(ids.getNumberOfElements());
            for (Long id:ids.getContent()) {
                Movement m=porId.get(id);
                if (m!=null) items.add(m);
            }
            return new Pagina<>(items,ids.getNumber()+1,ids.getSize(),ids.getTotalElements(),
                Math.max(1,ids.getTotalPages()));
        }
        Page<Movement> pagina=movements.buscar(null,q,patron(q),filtro,inicioDia(desde),finDia(hasta),solicitud);
        if (fueraDeRango(pagina)) {
            pagina=movements.buscar(null,q,patron(q),filtro,inicioDia(desde),finDia(hasta),
                solicitud.withPage(ultimaPagina(pagina)));
        }
        return Pagina.de(pagina);
    }

    /**
     * Historial paginado de un producto. El filtro por producto se aplica en
     * SQL, junto con la búsqueda, el tipo y el rango de fechas.
     */
    public Pagina<Movement> historialProducto(int page,int size,Long productId,String search,
            String kind,LocalDate desde,LocalDate hasta,String orden) {
        String q=normalizar(search);
        String filtro=texto(kind).toUpperCase(Locale.ROOT);
        PageRequest solicitud=PageRequest.of(indice(page),tamano(size),ordenMovimientos(orden));
        Page<Movement> pagina=movements.buscar(productId,q,patron(q),filtro,inicioDia(desde),
            finDia(hasta),solicitud);
        if (fueraDeRango(pagina)) {
            pagina=movements.buscar(productId,q,patron(q),filtro,inicioDia(desde),finDia(hasta),
                solicitud.withPage(ultimaPagina(pagina)));
        }
        return Pagina.de(pagina);
    }

    public Pagina<Lot> lotes(int page,int size,Long locationId,String search) {
        return lotes(page,size,locationId,search,null);
    }
    public Pagina<Lot> lotes(int page,int size,Long locationId,String search,String orden) {
        return lotes(page,size,locationId,search,"","",orden);
    }

    /**
     * Bodega paginada con filtros de ubicación, calidad y vencimiento. El
     * camino sin filtros evita joins y usa el índice de cantidad.
     */
    public Pagina<Lot> lotes(int page,int size,Long locationId,String search,String quality,
            String expiry,String orden) {
        String q=normalizar(search);
        String cal=calidad(quality);
        String ven=vencimiento(expiry);
        PageRequest solicitud=PageRequest.of(indice(page),tamano(size),ordenLotes(orden));
        Page<Lot> pagina=locationId==null && cal.isEmpty() && ven.isEmpty() && q.isEmpty()
            ? lots.findByQuantityGreaterThan(BigDecimal.ZERO,solicitud)
            : lots.buscar(locationId,cal,ven,clock.today(),clock.today().plusDays(14),q,patron(q),solicitud);
        if (fueraDeRango(pagina)) {
            PageRequest ultima=solicitud.withPage(ultimaPagina(pagina));
            pagina=locationId==null && cal.isEmpty() && ven.isEmpty() && q.isEmpty()
                ? lots.findByQuantityGreaterThan(BigDecimal.ZERO,ultima)
                : lots.buscar(locationId,cal,ven,clock.today(),clock.today().plusDays(14),q,patron(q),ultima);
        }
        return Pagina.de(pagina);
    }

    public List<Lot> positiveLots() { return lots.findByQuantityGreaterThanOrderByIdDesc(BigDecimal.ZERO); }

    public List<Lot> expiryLots() {
        return lots.findExpiring(clock.today().plusDays(14));
    }

    public record Dashboard(long productCount,long lowCount,long upcomingCount,long expiredCount,BigDecimal salesToday,BigDecimal stockValue,List<StockRow> low,List<Lot> expiring,List<DayTotal> week) {
        public Dashboard {
            low = low == null ? List.of() : List.copyOf(low);
            expiring = expiring == null ? List.of() : List.copyOf(expiring);
            week = week == null ? List.of() : List.copyOf(week);
        }

        // Copias defensivas: el record es inmutable, pero las listas de entrada
        // podrían ser mutables y SpotBugs (EI_EXPOSE_REP/REP2) lo detecta.
        @Override public List<StockRow> low() { return List.copyOf(low); }
        @Override public List<Lot> expiring() { return List.copyOf(expiring); }
        @Override public List<DayTotal> week() { return List.copyOf(week); }
    }
    public record DayTotal(LocalDate date,BigDecimal total,int width) {}
    public Dashboard dashboard() {
        LocalDate today=clock.today();
        List<StockRow> stock=stock("","","");
        List<StockRow> low=stock.stream().filter(r -> !"NORMAL".equals(r.status())).toList();
        List<Lot> expiring=expiryLots();
        BigDecimal value=lots.valorStock();
        Map<LocalDate,BigDecimal> totals=new HashMap<>();
        sales.findByCancelledFalseAndCreatedAtGreaterThanEqualOrderByCreatedAtAsc(today.minusDays(6).atStartOfDay())
            .forEach(s -> totals.merge(s.createdAt.toLocalDate(),s.total,BigDecimal::add));
        BigDecimal max=totals.values().stream().max(BigDecimal::compareTo).orElse(BigDecimal.ONE).max(BigDecimal.ONE);
        List<DayTotal> week=new ArrayList<>();
        for (int i=6;i>=0;i--) {
            LocalDate day=today.minusDays(i); BigDecimal total=totals.getOrDefault(day,BigDecimal.ZERO);
            week.add(new DayTotal(day,total,total.multiply(new BigDecimal("100")).divide(max,0,java.math.RoundingMode.HALF_UP).intValue()));
        }
        return new Dashboard(stock.size(),low.size(),expiring.stream().filter(l->!l.isExpired(today)).count(),
            expiring.stream().filter(l->l.isExpired(today)).count(),totals.getOrDefault(today,BigDecimal.ZERO),value,low,expiring,week);
    }

    // ------------------------------------------------------------------ stock

    private List<StockRow> filasDeStock(List<Product> catalogo,Long locationId) {
        if (catalogo.isEmpty()) return List.of();
        List<Long> ids=catalogo.stream().map(p -> p.id).toList();
        Map<Long,Resumen> resumenes=resumenes(ids,locationId);
        Map<Long,List<String>> ubicaciones=ubicaciones(ids,locationId);
        List<StockRow> filas=new ArrayList<>(catalogo.size());
        for (Product p:catalogo) {
            Resumen r=resumenes.getOrDefault(p.id,Resumen.VACIO);
            String lugares=String.join(" · ",ubicaciones.getOrDefault(p.id,List.of()));
            filas.add(new StockRow(p,r.physical(),r.available(),r.held(),r.expired(),lugares,r.nextExpiry()));
        }
        return filas;
    }

    private Map<Long,Resumen> resumenes(List<Long> ids,Long locationId) {
        Map<Long,Resumen> resultado=new HashMap<>();
        for (int desde=0;desde<ids.size();desde+=500) {
            List<Long> trozo=ids.subList(desde,Math.min(desde+500,ids.size()));
            for (Object[] fila:lots.resumenPorProductos(trozo,clock.today(),locationId)) {
                resultado.put(((Number)fila[0]).longValue(),
                    new Resumen(decimal(fila[1]),decimal(fila[2]),decimal(fila[3]),decimal(fila[4]),fecha(fila[5])));
            }
        }
        return resultado;
    }

    private Map<Long,List<String>> ubicaciones(List<Long> ids,Long locationId) {
        Map<Long,List<String>> resultado=new HashMap<>();
        for (int desde=0;desde<ids.size();desde+=500) {
            List<Long> trozo=ids.subList(desde,Math.min(desde+500,ids.size()));
            for (Object[] fila:lots.ubicacionesPorProductos(trozo,locationId)) {
                resultado.computeIfAbsent(((Number)fila[0]).longValue(),k -> new ArrayList<>()).add((String)fila[1]);
            }
        }
        return resultado;
    }

    private static BigDecimal decimal(Object valor) {
        if (valor==null) return BigDecimal.ZERO;
        if (valor instanceof BigDecimal b) return b;
        return new BigDecimal(valor.toString());
    }

    private static LocalDate fecha(Object valor) {
        if (valor==null) return null;
        if (valor instanceof LocalDate d) return d;
        if (valor instanceof java.sql.Date d) return d.toLocalDate();
        return LocalDate.parse(valor.toString());
    }

    // ------------------------------------------------------------- paginación

    private static int indice(int page) { return Math.max(1,page)-1; }

    private static int tamano(int size) { return size<1 ? 20 : Math.min(100,size); }

    /**
     * Una página pedida más allá del final se sirve como la última página real.
     * Sin resultados no existe ninguna página con contenido: la única real es la
     * primera, así que cualquier otra página solicitada también se normaliza a
     * {@code page=1} (con {@code totalPages=1} e {@code items} vacío).
     */
    private static boolean fueraDeRango(Page<?> pagina) {
        return pagina.getNumber()>=Math.max(1,pagina.getTotalPages());
    }

    /** Índice 0-based de la última página real; 0 cuando el listado está vacío. */
    private static int ultimaPagina(Page<?> pagina) {
        return Math.max(0,pagina.getTotalPages()-1);
    }

    private static LocalDateTime inicioDia(LocalDate fecha) {
        return fecha==null ? null : fecha.atStartOfDay();
    }

    /** Extremo superior semiabierto: incluye todo el día {@code fecha}. */
    private static LocalDateTime finDia(LocalDate fecha) {
        return fecha==null ? null : fecha.plusDays(1).atStartOfDay();
    }

    private static String normalizar(String valor) {
        return valor==null ? "" : valor.trim().toLowerCase(Locale.ROOT);
    }

    /** Búsqueda exacta por número de venta cuando el texto es solo dígitos. */
    private static Long identificador(String valor) {
        if (valor==null || valor.isEmpty() || valor.length()>18 || !valor.chars().allMatch(Character::isDigit)) {
            return null;
        }
        try {
            return Long.valueOf(valor);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String texto(String valor) { return valor==null ? "" : valor.trim(); }

    private static boolean esArchivado(String status) { return "ARCHIVADO".equalsIgnoreCase(texto(status)); }

    private static String estado(String status) { return texto(status).toUpperCase(Locale.ROOT); }

    private static String estadoVenta(String status) {
        return switch (texto(status).toUpperCase(Locale.ROOT)) {
            case "ANULADA" -> "ANULADA";
            case "REGISTRADA" -> "REGISTRADA";
            default -> "";
        };
    }

    private static String pago(String value) {
        String pago=texto(value).toUpperCase(Locale.ROOT);
        return Set.of("EFECTIVO","TARJETA","TRANSFERENCIA").contains(pago) ? pago : "";
    }

    private static String calidad(String value) {
        String calidad=texto(value).toUpperCase(Locale.ROOT);
        return "APTO".equals(calidad) || "RETENIDO".equals(calidad) ? calidad : "";
    }

    private static String vencimiento(String value) {
        return switch (texto(value).toUpperCase(Locale.ROOT)) {
            case "VENCIDOS" -> "VENCIDOS";
            case "POR_VENCER" -> "POR_VENCER";
            case "SIN_FECHA" -> "SIN_FECHA";
            default -> "";
        };
    }

    /** Patrón LIKE con escape para que % y _ se busquen como texto literal. */
    private static String patron(String busqueda) {
        String q=normalizar(busqueda);
        if (q.isEmpty()) return "%";
        return "%" + q.replace("!","!!").replace("%","!%").replace("_","!_") + "%";
    }

    private static Sort ordenVentas(String orden) {
        return switch (normalizar(orden)) {
            case "antiguas" -> Sort.by(Sort.Order.asc("id"));
            case "fecha" -> Sort.by(Sort.Order.desc("createdAt"));
            case "total" -> Sort.by(Sort.Order.desc("total"),Sort.Order.desc("id"));
            default -> Sort.by(Sort.Order.desc("id"));
        };
    }

    private static Sort ordenMovimientos(String orden) {
        return switch (normalizar(orden)) {
            case "antiguos" -> Sort.by(Sort.Order.asc("id"));
            case "fecha" -> Sort.by(Sort.Order.desc("createdAt"));
            case "tipo" -> Sort.by(Sort.Order.asc("kind"),Sort.Order.desc("id"));
            default -> Sort.by(Sort.Order.desc("id"));
        };
    }

    private static Sort ordenProductos(String orden) {
        return switch (normalizar(orden)) {
            case "precio" -> Sort.by(Sort.Order.desc("salePrice"),Sort.Order.asc("name"));
            case "categoria" -> Sort.by(Sort.Order.asc("category"),Sort.Order.asc("name"));
            case "minimo" -> Sort.by(Sort.Order.desc("minimumStock"),Sort.Order.asc("name"));
            default -> Sort.by(Sort.Order.asc("name"),Sort.Order.asc("sku"));
        };
    }

    private static Sort ordenLotes(String orden) {
        return switch (normalizar(orden)) {
            case "vencimiento" -> Sort.by(Sort.Order.asc("expiresOn"),Sort.Order.asc("id"));
            case "cantidad" -> Sort.by(Sort.Order.desc("quantity"),Sort.Order.desc("id"));
            default -> Sort.by(Sort.Order.desc("id"));
        };
    }
}

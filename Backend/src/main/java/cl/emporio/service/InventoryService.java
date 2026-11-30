package cl.emporio.service;

import cl.emporio.model.*;
import cl.emporio.repository.*;
import cl.emporio.service.command.*;
import cl.emporio.service.metricas.MetricasInventario;
import jakarta.persistence.EntityManager;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.*;
import java.time.LocalDate;
import java.util.*;

@Service
@Transactional
public class InventoryService {
    public static final List<String> CATEGORIES=List.of("Frutos secos","Quesos","Semillas","Deshidratados","Otros");
    private final ProductRepository products;
    private final LotRepository lots;
    private final LocationRepository locations;
    private final SupplierRepository suppliers;
    private final SaleRepository sales;
    private final SaleLineRepository lines;
    private final MovementRepository movements;
    private final UserRepository users;
    private final PasswordEncoder passwords;
    private final BusinessClock clock;
    private final EntityManager em;
    private final MetricasInventario metricas;

    public InventoryService(ProductRepository products, LotRepository lots, LocationRepository locations,
        SupplierRepository suppliers, SaleRepository sales, SaleLineRepository lines,
        MovementRepository movements, UserRepository users, PasswordEncoder passwords,
        BusinessClock clock, EntityManager em, MetricasInventario metricas) {
        this.products=products; this.lots=lots; this.locations=locations; this.suppliers=suppliers;
        this.sales=sales; this.lines=lines; this.movements=movements; this.users=users;
        this.passwords=passwords; this.clock=clock; this.em=em; this.metricas=metricas;
    }

    public Product saveProduct(ProductCommand c) {
        Product p=c.id()==null ? new Product() : lockProduct(c.id());
        String sku=required(c.sku(),40,"Código").toUpperCase(Locale.ROOT);
        if (!sku.matches("[A-Z0-9_-]+")) throw new BusinessException("El código contiene caracteres no permitidos.");
        products.findBySkuIgnoreCase(sku).filter(other -> !Objects.equals(other.id,c.id()))
            .ifPresent(other -> { throw new BusinessException("Ese código ya está registrado."); });
        if (!oneOf(c.category(),CATEGORIES) || !oneOf(c.unit(),List.of("kg","unidad")))
            throw new BusinessException("Categoría o unidad no válida.");
        if (c.id()!=null && !p.unit.equals(c.unit()) && !lots.findByProductIdOrderByIdAsc(c.id()).isEmpty())
            throw new BusinessException("No se puede cambiar la unidad de un producto que ya tiene movimientos.");
        p.sku=sku; p.name=required(c.name(),120,"Nombre"); p.category=c.category(); p.unit=c.unit();
        p.minimumStock=quantity(c.minimumStock(),p.unit,true); p.salePrice=money(c.salePrice());
        p.description=optional(c.description(),500); return products.save(p);
    }

    public void toggleProduct(Long id) {
        Product p=lockProduct(id);
        if (p.active && lots.findByProductIdOrderByIdAsc(id).stream().anyMatch(l -> l.quantity.signum()>0))
            throw new BusinessException("El producto todavía tiene existencias. Ajusta sus lotes antes de archivarlo.");
        p.active=!p.active;
    }

    public Location saveLocation(LocationCommand c) {
        Location l=c.id()==null ? new Location() : locations.findById(c.id()).orElseThrow(() -> new BusinessException("Ubicación no encontrada."));
        String name=required(c.name(),80,"Nombre");
        locations.findByNameIgnoreCase(name).filter(other -> !Objects.equals(other.id,c.id()))
            .ifPresent(other -> { throw new BusinessException("Ya existe una ubicación con ese nombre."); });
        l.name=name; l.description=required(c.description(),250,"Referencia para encontrar los productos");
        return locations.save(l);
    }

    public Supplier saveSupplier(SupplierCommand c) {
        Supplier s=c.id()==null ? new Supplier() : suppliers.findById(c.id()).orElseThrow(() -> new BusinessException("Proveedor no encontrado."));
        s.name=required(c.name(),120,"Nombre"); s.contact=optional(c.contact(),100);
        s.phone=optional(c.phone(),40); s.notes=optional(c.notes(),250); return suppliers.save(s);
    }

    public Lot receive(ReceiveLotCommand c) {
        Product p=lockProduct(c.productId());
        if (!p.active) throw new BusinessException("El producto está archivado.");
        if (c.receivedOn()==null || c.receivedOn().isAfter(clock.today())) throw new BusinessException("La fecha de recepción no puede ser futura.");
        if (c.expiresOn()!=null && (c.expiresOn().isBefore(c.receivedOn()) || c.expiresOn().isBefore(clock.today())))
            throw new BusinessException("No puedes recibir un lote vencido o con vencimiento anterior a su recepción.");
        if (!oneOf(c.quality(),List.of("APTO","RETENIDO"))) throw new BusinessException("Estado de calidad no válido.");
        Lot l=new Lot(); l.product=p;
        l.location=locations.findById(c.locationId()).orElseThrow(() -> new BusinessException("Ubicación no encontrada."));
        l.supplier=c.supplierId()==null ? null : suppliers.findById(c.supplierId()).orElseThrow(() -> new BusinessException("Proveedor no encontrado."));
        l.code=required(c.code(),60,"Lote"); l.quantity=quantity(c.quantity(),p.unit,false);
        l.unitCost=money(c.unitCost()); l.receivedOn=c.receivedOn(); l.expiresOn=c.expiresOn(); l.quality=c.quality();
        lots.save(l); audit(l,"ENTRADA",l.quantity,c.actor(),required(c.reason(),250,"Referencia"),null); metricas.loteRecibido(); return l;
    }

    public void transfer(TransferCommand c) {
        Lot source=lockedLot(c.lotId());
        BigDecimal q=quantity(c.amount(),source.product.unit,false);
        if (Objects.equals(source.location.id,c.destinationId())) throw new BusinessException("El destino debe ser una ubicación diferente.");
        if (q.compareTo(source.quantity)>0) throw new BusinessException("No hay suficiente stock en ese lote.");
        Location destination=locations.findById(c.destinationId()).orElseThrow(() -> new BusinessException("Destino no encontrado."));
        String reason=required(c.reason(),250,"Motivo");
        Lot target=new Lot(); target.product=source.product; target.location=destination; target.supplier=source.supplier;
        target.code=source.code; target.quantity=q; target.unitCost=source.unitCost;
        target.receivedOn=source.receivedOn; target.expiresOn=source.expiresOn; target.quality=source.quality;
        lots.save(target); source.quantity=source.quantity.subtract(q);
        audit(source,"TRASLADO SALIDA",q.negate(),c.actor(),reason,null);
        audit(target,"TRASLADO ENTRADA",q,c.actor(),reason,null);
    }

    public void adjust(AdjustStockCommand c) {
        Lot l=lockedLot(c.lotId()); BigDecimal q=quantity(c.counted(),l.product.unit,true);
        String reason=required(c.reason(),250,"Motivo del conteo o merma");
        BigDecimal delta=q.subtract(l.quantity);
        if (delta.signum()==0) throw new BusinessException("El conteo coincide con el stock actual. No hay ajuste que registrar.");
        l.quantity=q; audit(l,"AJUSTE",delta,c.actor(),reason,null);
    }

    public void quality(QualityChangeCommand c) {
        Lot l=lockedLot(c.lotId());
        if (!oneOf(c.quality(),List.of("APTO","RETENIDO"))) throw new BusinessException("Estado de calidad no válido.");
        if (l.quality.equals(c.quality())) throw new BusinessException("El lote ya tiene ese estado.");
        l.quality=c.quality(); audit(l,"CALIDAD",BigDecimal.ZERO,c.actor(),required(c.reason(),220,"Motivo")+" ["+c.quality()+"]",null);
    }

    public Sale sell(SellCommand c) {
        List<SaleLineInput> items=c.items();
        if (!oneOf(c.payment(),List.of("EFECTIVO","TARJETA","TRANSFERENCIA"))) throw new BusinessException("Medio de pago no válido.");
        if (items==null || items.isEmpty() || items.size()>50) throw new BusinessException("Agrega entre 1 y 50 productos a la venta.");
        if (!locations.existsById(c.locationId())) throw new BusinessException("Ubicación no encontrada.");
        // Todas las escrituras de stock bloquean los productos, siempre en orden de id.
        // Así dos ventas no pueden consumir simultáneamente las mismas existencias.
        SortedMap<Long,BigDecimal> requested=new TreeMap<>();
        for (SaleLineInput item:items) {
            if (item.productId()==null || item.quantity()==null) throw new BusinessException("Completa cada producto y cantidad.");
            if (item.quantity().signum()<=0) throw new BusinessException("La cantidad debe ser mayor que cero.");
            requested.merge(item.productId(),item.quantity(),BigDecimal::add);
        }
        Map<Long,Product> locked=new LinkedHashMap<>();
        requested.keySet().forEach(id -> locked.put(id,lockProduct(id)));
        Sale sale=new Sale(); sale.createdAt=clock.now(); sale.actor=c.actor(); sale.paymentMethod=c.payment(); sale.total=BigDecimal.ZERO;
        sales.save(sale);
        for (Map.Entry<Long,BigDecimal> entry:requested.entrySet()) {
            Product p=locked.get(entry.getKey());
            if (!p.active) throw new BusinessException("El producto "+p.name+" está archivado.");
            BigDecimal remaining=quantity(entry.getValue(),p.unit,false);
            List<Lot> eligible=lots.findByProductIdOrderByIdAsc(p.id).stream()
                .filter(l -> Objects.equals(l.location.id,c.locationId()) && available(l,clock.today()))
                .sorted(Comparator.comparing((Lot l)->l.expiresOn,Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparing(l->l.receivedOn).thenComparing(l->l.id)).toList();
            BigDecimal stock=eligible.stream().map(l->l.quantity).reduce(BigDecimal.ZERO,BigDecimal::add);
            if (remaining.compareTo(stock)>0) throw new BusinessException("Stock insuficiente de "+p.name+" en la ubicación elegida. Disponible: "+stock.stripTrailingZeros().toPlainString()+" "+p.unit+".");
            BigDecimal productSubtotal=remaining.multiply(p.salePrice).setScale(0,RoundingMode.HALF_UP);
            BigDecimal allocated=BigDecimal.ZERO;
            for (Lot lot:eligible) {
                if (remaining.signum()==0) break;
                BigDecimal taken=remaining.min(lot.quantity); remaining=remaining.subtract(taken);
                SaleLine line=new SaleLine(); line.sale=sale; line.lot=lot; line.quantity=taken; line.unitPrice=p.salePrice;
                // El último tramo recibe el residuo: dividir una venta entre lotes no altera su precio.
                line.subtotal=remaining.signum()==0 ? productSubtotal.subtract(allocated) : taken.multiply(p.salePrice).setScale(0,RoundingMode.DOWN);
                allocated=allocated.add(line.subtotal); lines.save(line);
                lot.quantity=lot.quantity.subtract(taken); audit(lot,"VENTA",taken.negate(),c.actor(),"Venta #"+sale.id,sale);
            }
            sale.total=sale.total.add(productSubtotal);
        }
        metricas.ventaCreada();
        return sale;
    }

    public void cancelSale(CancelSaleCommand c) {
        Sale sale=sales.lockById(c.saleId()).orElseThrow(() -> new BusinessException("Venta no encontrada."));
        if (sale.cancelled) throw new BusinessException("Esta venta ya está anulada.");
        String reason=required(c.reason(),250,"Motivo de anulación");
        List<SaleLine> saleLines=lines.findBySaleIdOrderByIdAsc(c.saleId());
        saleLines.stream().map(l -> l.lot.product.id).distinct().sorted().forEach(this::lockProduct);
        for (SaleLine line:saleLines) {
            em.refresh(line.lot);
            line.lot.quantity=line.lot.quantity.add(line.quantity);
            audit(line.lot,"ANULACIÓN",line.quantity,c.actor(),reason,sale);
            em.flush(); // Un producto puede haber sido vendido desde varios tramos del mismo lote.
        }
        sale.cancelled=true; sale.cancellationReason=reason; metricas.anulada();
    }

    public AppUser createUser(UserCommand c) {
        if (c.password()==null || c.password().length()<10 || c.password().getBytes(java.nio.charset.StandardCharsets.UTF_8).length>72)
            throw new BusinessException("La contraseña debe tener al menos 10 caracteres y hasta 72 bytes.");
        String username=required(c.username(),80,"Usuario").toLowerCase(Locale.ROOT);
        if (!username.matches("[a-z0-9._-]+")) throw new BusinessException("Nombre de usuario no válido.");
        if (users.findByUsernameIgnoreCase(username).isPresent()) throw new BusinessException("El usuario ya existe.");
        if (!oneOf(c.role(),List.of("ADMIN","VENTAS"))) throw new BusinessException("Rol no válido.");
        AppUser u=new AppUser(); u.username=username; u.displayName=required(c.displayName(),120,"Nombre");
        u.role=c.role(); u.passwordHash=passwords.encode(c.password()); return users.save(u);
    }

    /**
     * Habilita o deshabilita una cuenta. Nadie puede darse de baja a sí mismo y el
     * sistema no puede quedar sin al menos un administrador activo.
     */
    public AppUser toggleUser(Long id,String actor) {
        AppUser u=users.findById(id).orElseThrow(() -> new BusinessException("Usuario no encontrado."));
        if (u.enabled && u.username.equalsIgnoreCase(actor))
            throw new BusinessException("No puedes deshabilitar tu propio usuario.");
        if (u.enabled && "ADMIN".equals(u.role)) {
            long administradoresActivos=users.findAllByOrderByDisplayNameAsc().stream()
                .filter(otro -> otro.enabled && "ADMIN".equals(otro.role)).count();
            if (administradoresActivos<=1) throw new BusinessException("No puedes deshabilitar al último administrador activo.");
        }
        u.enabled=!u.enabled; return u;
    }

    public void changePassword(PasswordChangeCommand c) {
        AppUser u=users.findByUsernameIgnoreCase(c.username()).orElseThrow(() -> new BusinessException("Usuario no encontrado."));
        if (c.currentPassword()==null || !passwords.matches(c.currentPassword(),u.passwordHash))
            throw new BusinessException("La contraseña actual no es correcta.");
        if (c.newPassword()==null || c.newPassword().length()<10 || c.newPassword().getBytes(java.nio.charset.StandardCharsets.UTF_8).length>72)
            throw new BusinessException("La nueva contraseña debe tener al menos 10 caracteres y hasta 72 bytes.");
        if (!c.newPassword().equals(c.confirmation())) throw new BusinessException("Las nuevas contraseñas no coinciden.");
        if (passwords.matches(c.newPassword(),u.passwordHash)) throw new BusinessException("Elige una contraseña diferente de la actual.");
        u.passwordHash=passwords.encode(c.newPassword());
    }

    private Product lockProduct(Long id) {
        if (id==null) throw new BusinessException("Selecciona un producto.");
        Product p=products.lockById(id).orElseThrow(() -> new BusinessException("Producto no encontrado."));
        em.refresh(p); return p;
    }
    private Lot lockedLot(Long id) {
        Lot l=lots.findById(id).orElseThrow(() -> new BusinessException("Lote no encontrado."));
        lockProduct(l.product.id); em.refresh(l); return l;
    }
    private void audit(Lot lot,String kind,BigDecimal q,String actor,String reason,Sale sale) {
        Movement m=new Movement(); m.lot=lot; m.kind=kind; m.quantity=q; m.createdAt=clock.now();
        m.actor=actor; m.reason=reason; m.sale=sale; movements.save(m);
    }
    public static boolean available(Lot l, LocalDate today) {
        return l.quantity.signum()>0 && "APTO".equals(l.quality) && !l.isExpired(today);
    }
    public static BigDecimal quantity(BigDecimal n,String unit,boolean allowZero) {
        if (n==null || n.signum()<0 || (!allowZero && n.signum()==0) || n.compareTo(new BigDecimal("999999999.999"))>0)
            throw new BusinessException("Cantidad fuera de rango.");
        if (n.stripTrailingZeros().scale()>3 || ("unidad".equals(unit) && n.stripTrailingZeros().scale()>0))
            throw new BusinessException("Usa hasta 3 decimales para kg y cantidades enteras para unidades.");
        return n.setScale(3);
    }
    private static BigDecimal money(BigDecimal n) {
        if (n==null || n.signum()<0 || n.compareTo(new BigDecimal("999999999999"))>0 || n.stripTrailingZeros().scale()>0)
            throw new BusinessException("El precio debe ser un monto entero en pesos chilenos, mayor o igual a cero.");
        return n.setScale(0);
    }
    private static String required(String s,int max,String field) {
        if (s==null || s.isBlank() || s.trim().length()>max) throw new BusinessException(field+": completa un valor de hasta "+max+" caracteres.");
        return s.trim();
    }
    private static String optional(String s,int max) {
        if (s!=null && s.trim().length()>max) throw new BusinessException("El texto supera el máximo de "+max+" caracteres.");
        return s==null ? "" : s.trim();
    }
    /** Contiene un valor nulable sin que una lista inmutable lance NullPointerException. */
    private static boolean oneOf(String value,List<String> allowed) {
        return value!=null && allowed.contains(value);
    }
}

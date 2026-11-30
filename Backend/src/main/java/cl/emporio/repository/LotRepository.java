package cl.emporio.repository;
import cl.emporio.model.Lot;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

public interface LotRepository extends JpaRepository<Lot,Long> {
    /**
     * Lotes de un producto con sus relaciones de presentación ya resueltas en
     * la misma consulta (producto, ubicación y proveedor). Evita el N+1 que
     * aparecía al recorrer los lotes desde las pantallas y desde FEFO.
     */
    @EntityGraph(attributePaths={"product","location","supplier"})
    List<Lot> findByProductIdOrderByIdAsc(Long id);

    @EntityGraph(attributePaths={"product","location"})
    List<Lot> findAllByOrderByIdDesc();

    /** Sustituye a findAll().filter(quantity > 0) de la pantalla de bodega. */
    @EntityGraph(attributePaths={"product","location"})
    List<Lot> findByQuantityGreaterThanOrderByIdDesc(BigDecimal quantity);

    /** Alertas de vencimiento filtradas y ordenadas por la base de datos. */
    @EntityGraph(attributePaths={"product","location"})
    @Query("""
        select l from Lot l
        where l.quantity > 0 and l.expiresOn is not null and l.expiresOn <= :limit
        order by l.expiresOn asc, l.id asc
        """)
    List<Lot> findExpiring(@Param("limit") LocalDate limit);

    /** Página de bodega sin filtros: conteo simple y asociaciones en la página. */
    @EntityGraph(attributePaths={"product","location"})
    Page<Lot> findByQuantityGreaterThan(BigDecimal quantity, Pageable pageable);

    /**
     * Página de bodega con producto y ubicación resueltos en la consulta.
     * Filtra por ubicación, calidad y estado de vencimiento:
     * {@code VENCIDOS} (antes de hoy), {@code POR_VENCER} (hoy hasta el límite
     * de alertas) y {@code SIN_FECHA} (sin fecha de vencimiento).
     */
    @EntityGraph(attributePaths={"product","location"})
    @Query("""
        select l from Lot l
        where l.quantity > 0
          and (:locationId is null or l.location.id = :locationId)
          and (:quality = '' or l.quality = :quality)
          and (:expiry = '' or
               (:expiry = 'VENCIDOS' and l.expiresOn is not null and l.expiresOn < :today)
               or (:expiry = 'POR_VENCER' and l.expiresOn is not null
                   and l.expiresOn >= :today and l.expiresOn <= :limit)
               or (:expiry = 'SIN_FECHA' and l.expiresOn is null))
          and (:q = '' or lower(l.product.name) like :patron escape '!'
               or lower(l.product.sku) like :patron escape '!'
               or lower(l.code) like :patron escape '!')
        """)
    Page<Lot> buscar(@Param("locationId") Long locationId,
                     @Param("quality") String quality,
                     @Param("expiry") String expiry,
                     @Param("today") LocalDate today,
                     @Param("limit") LocalDate limit,
                     @Param("q") String q,
                     @Param("patron") String patron,
                     Pageable pageable);

    /**
     * Totales de stock por producto en una sola consulta agregada. Reemplaza
     * el recorrido en memoria de todos los lotes para calcular físico,
     * disponible, retenido, vencido y próximo vencimiento.
     *
     * <p>{@code locationId} es opcional: si llega, todas las columnas se
     * calculan solo con los lotes de esa ubicación. Así la pantalla de venta
     * ofrece exactamente lo que se puede vender desde el lugar elegido, con la
     * misma regla de disponibilidad de {@code InventoryService.available}
     * (cantidad positiva, calidad APTO y sin vencer). Un producto sin lotes en
     * la ubicación no devuelve fila y el servicio lo trata como disponible cero.</p>
     */
    @Query("""
        select l.product.id,
               coalesce(sum(l.quantity), 0),
               coalesce(sum(case when l.quantity > 0 and l.quality = 'APTO'
                    and (l.expiresOn is null or l.expiresOn >= :today) then l.quantity else 0 end), 0),
               coalesce(sum(case when l.quality = 'RETENIDO'
                    and (l.expiresOn is null or l.expiresOn >= :today) then l.quantity else 0 end), 0),
               coalesce(sum(case when l.expiresOn is not null and l.expiresOn < :today
                    then l.quantity else 0 end), 0),
               min(case when l.quantity > 0 and l.quality = 'APTO'
                    and (l.expiresOn is null or l.expiresOn >= :today) then l.expiresOn else null end)
        from Lot l
        where l.product.id in :ids
          and (:locationId is null or l.location.id = :locationId)
        group by l.product.id
        """)
    List<Object[]> resumenPorProductos(@Param("ids") Collection<Long> ids, @Param("today") LocalDate today,
                                      @Param("locationId") Long locationId);

    /**
     * Ubicaciones con existencias por producto, para armar el texto de la tabla.
     * Con {@code locationId} solo se devuelve esa ubicación, coherente con los
     * totales filtrados de {@link #resumenPorProductos}.
     */
    @Query("""
        select distinct l.product.id, l.location.name
        from Lot l
        where l.product.id in :ids and l.quantity > 0
          and (:locationId is null or l.location.id = :locationId)
        order by l.location.name asc
        """)
    List<Object[]> ubicacionesPorProductos(@Param("ids") Collection<Long> ids,
                                           @Param("locationId") Long locationId);

    /** Valor del inventario físico; antes se calculaba recorriendo todos los lotes. */
    @Query("select coalesce(sum(l.quantity * l.unitCost), 0) from Lot l where l.quantity > 0")
    BigDecimal valorStock();

    /**
     * Conciliación de stock en <strong>una sola consulta agregada</strong>: una fila
     * por lote, de id descendente, con las existencias registradas, la suma firmada
     * de sus movimientos y cuántos movimientos la respaldan. No carga el historial
     * completo ni entidades con asociaciones EAGER; la comprobación
     * {@code lots.quantity == sum(movements.quantity)} se resuelve en la base.
     *
     * <p>Columnas: {@code [0] loteId}, {@code [1] código}, {@code [2] productoId},
     * {@code [3] producto}, {@code [4] ubicación}, {@code [5] lots.quantity},
     * {@code [6] sum(movements.quantity)} (nulo si el lote no tiene movimientos)
     * y {@code [7] cantidad de movimientos}.</p>
     */
    @Query("""
        select l.id, l.code, l.product.id, l.product.name, l.location.name,
               l.quantity, sum(m.quantity), count(m)
        from Lot l
        left join Movement m on m.lot = l
        group by l.id, l.code, l.product.id, l.product.name, l.location.name, l.quantity
        order by l.id desc
        """)
    List<Object[]> conciliacionPorLote();

    /**
     * Cantidad de lotes disponibles según la regla FEFO de
     * {@code InventoryService.available}: stock positivo, calidad APTO y sin vencer
     * (un lote que vence hoy todavía cuenta). Es una agregación en SQL, pensada para el
     * gauge de Prometheus: no carga los lotes ni resuelve sus asociaciones.
     */
    @Query("""
        select count(l)
        from Lot l
        where l.quantity > 0 and l.quality = 'APTO'
          and (l.expiresOn is null or l.expiresOn >= :today)
        """)
    long countAptos(@Param("today") LocalDate today);
}

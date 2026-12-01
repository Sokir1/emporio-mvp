package cl.emporio.repository;
import cl.emporio.model.Product;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.time.LocalDate;
import java.util.*;

public interface ProductRepository extends JpaRepository<Product,Long> {
    List<Product> findAllByOrderByNameAsc();
    Optional<Product> findBySkuIgnoreCase(String sku);

    /** Catálogo activo sin filtros: camino rápido de la paginación por defecto. */
    Page<Product> findByActiveTrue(Pageable pageable);
    List<Product> findByActiveTrue();

    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select p from Product p where p.id = :id")
    Optional<Product> lockById(Long id);

    /**
     * Catálogo filtrado en base de datos. El stock disponible se resuelve con
     * subconsultas agregadas (sum/coalesce) en lugar de cargar todos los lotes
     * y agruparlos en memoria. La búsqueda también mira las ubicaciones de los
     * lotes, igual que la pantalla de productos.
     *
     * <p>No lleva ORDER BY fijo para que el {@link Pageable} aplique solo los
     * criterios de la lista blanca definida en InventoryQueries.</p>
     */
    @Query("""
        select p from Product p
        where p.active = :active
          and (:category = '' or p.category = :category)
          and (:q = '' or lower(p.name) like :patron escape '!'
               or lower(p.sku) like :patron escape '!'
               or exists (select 1 from Lot l join l.location loc
                          where l.product = p
                            and (:locationId is null or l.location.id = :locationId)
                            and lower(loc.name) like :patron escape '!'))
          and (:status = '' or
               (:status = 'AGOTADO' and coalesce((select sum(case when l.quantity > 0 and l.quality = 'APTO'
                        and (l.expiresOn is null or l.expiresOn >= :today) then l.quantity else 0 end)
                    from Lot l where l.product = p and (:locationId is null or l.location.id = :locationId)), 0) = 0)
               or (:status = 'BAJO' and coalesce((select sum(case when l.quantity > 0 and l.quality = 'APTO'
                        and (l.expiresOn is null or l.expiresOn >= :today) then l.quantity else 0 end)
                    from Lot l where l.product = p and (:locationId is null or l.location.id = :locationId)), 0) > 0
                   and coalesce((select sum(case when l.quantity > 0 and l.quality = 'APTO'
                        and (l.expiresOn is null or l.expiresOn >= :today) then l.quantity else 0 end)
                    from Lot l where l.product = p and (:locationId is null or l.location.id = :locationId)), 0) <= p.minimumStock)
               or (:status = 'NORMAL' and coalesce((select sum(case when l.quantity > 0 and l.quality = 'APTO'
                        and (l.expiresOn is null or l.expiresOn >= :today) then l.quantity else 0 end)
                    from Lot l where l.product = p and (:locationId is null or l.location.id = :locationId)), 0) > p.minimumStock))
        """)
    Page<Product> buscar(@Param("active") boolean active,
                         @Param("category") String category,
                         @Param("q") String q,
                         @Param("patron") String patron,
                         @Param("status") String status,
                         @Param("today") LocalDate today,
                         @Param("locationId") Long locationId,
                         Pageable pageable);
}

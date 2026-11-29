package cl.emporio.repository;
import cl.emporio.model.Movement;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.Collection;
import java.util.List;

public interface MovementRepository extends JpaRepository<Movement,Long> {
    /**
     * Portada y compatibilidad: una sola consulta trae lote, producto,
     * ubicación y venta asociados. Antes, cada movimiento disparaba consultas
     * adicionales para resolver esas relaciones.
     */
    @EntityGraph(attributePaths={"lot","lot.product","lot.location","sale"})
    List<Movement> findTop200ByOrderByIdDesc();

    @EntityGraph(attributePaths={"lot","lot.product","lot.location","sale"})
    List<Movement> findTop6ByOrderByIdDesc();

    @EntityGraph(attributePaths={"lot","lot.product","sale"})
    List<Movement> findByLotProductIdOrderByIdDesc(Long id);

    /**
     * Primera fase de la paginación sin filtros: solo IDs y conteo. Al no
     * unir relaciones, MariaDB usa el índice de la fecha o de la clave
     * primaria y evita ordenar las 50.000 filas del historial.
     */
    @Query("select m.id from Movement m")
    Page<Long> findIds(Pageable pageable);

    /** Segunda fase: trae únicamente las filas de la página con sus relaciones. */
    @EntityGraph(attributePaths={"lot","lot.product","lot.location","sale"})
    @Query("select m from Movement m where m.id in :ids")
    List<Movement> findByIdIn(@Param("ids") Collection<Long> ids);

    /**
     * Historial paginado con filtros aplicados en SQL. El {@link Pageable}
     * recibe únicamente los órdenes de la lista blanca de InventoryQueries.
     */
    @EntityGraph(attributePaths={"lot","lot.product","lot.location","sale"})
    @Query("""
        select m from Movement m
        where (:q = '' or lower(m.lot.product.name) like :patron escape '!'
               or lower(m.lot.code) like :patron escape '!'
               or lower(m.actor) like :patron escape '!'
               or lower(m.reason) like :patron escape '!')
          and (:kind = '' or m.kind = :kind)
        """)
    Page<Movement> buscar(@Param("q") String q,
                          @Param("patron") String patron,
                          @Param("kind") String kind,
                          Pageable pageable);
}

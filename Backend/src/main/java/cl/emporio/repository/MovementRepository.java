package cl.emporio.repository;
import cl.emporio.model.Movement;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

public interface MovementRepository extends JpaRepository<Movement,Long> {
    /**
     * Portada: una sola consulta trae lote, producto, ubicación y venta
     * asociados. Antes, cada movimiento disparaba consultas adicionales para
     * resolver esas relaciones.
     */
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
     * Historial paginado con filtros aplicados en SQL. {@code productId}
     * acota el historial de un producto; {@code desde}/{@code hasta} son un
     * rango de fechas exclusivo en el extremo superior, ya convertido por
     * InventoryQueries. El {@link Pageable} recibe únicamente los órdenes de
     * la lista blanca.
     */
    @EntityGraph(attributePaths={"lot","lot.product","lot.location","sale"})
    @Query("""
        select m from Movement m
        where (:productId is null or m.lot.product.id = :productId)
          and (:q = '' or lower(m.lot.product.name) like :patron escape '!'
               or lower(m.lot.code) like :patron escape '!'
               or lower(m.actor) like :patron escape '!'
               or lower(m.reason) like :patron escape '!')
          and (:kind = '' or m.kind = :kind)
          and (:desde is null or m.createdAt >= :desde)
          and (:hasta is null or m.createdAt < :hasta)
        """)
    Page<Movement> buscar(@Param("productId") Long productId,
                          @Param("q") String q,
                          @Param("patron") String patron,
                          @Param("kind") String kind,
                          @Param("desde") LocalDateTime desde,
                          @Param("hasta") LocalDateTime hasta,
                          Pageable pageable);
}

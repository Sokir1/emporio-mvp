package cl.emporio.repository;
import cl.emporio.model.Sale;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.time.LocalDateTime;
import java.util.*;
public interface SaleRepository extends JpaRepository<Sale,Long> {
    /** Ventana acotada y sin anuladas: usa el índice (cancelled, created_at). */
    List<Sale> findByCancelledFalseAndCreatedAtGreaterThanEqualOrderByCreatedAtAsc(LocalDateTime desde);

    /**
     * Ventas válidas de un período con el límite superior resuelto en SQL: usa el
     * índice (cancelled, created_at) y evita traer ventas fuera de rango para
     * descartarlas en memoria. {@code hastaExclusivo} es el inicio del día
     * siguiente a {@code hasta}, de modo que el día {@code hasta} queda completo.
     */
    @Query("""
        select s from Sale s
        where s.cancelled = false
          and s.createdAt >= :desde
          and s.createdAt < :hastaExclusivo
        order by s.createdAt asc
        """)
    List<Sale> ventasDelPeriodo(@Param("desde") LocalDateTime desde,
                                @Param("hastaExclusivo") LocalDateTime hastaExclusivo);

    /**
     * Historial de ventas paginado y filtrado en SQL. La búsqueda mira al
     * responsable, el medio de pago y el número de venta: un texto numérico se
     * interpreta como número de venta exacto y no se combina con coincidencias
     * parciales de responsable o medio de pago. El estado separa registradas de
     * anuladas y el rango de fechas es inclusivo por día (el controlador
     * convierte {@code hasta} al inicio del día siguiente).
     * El {@link Pageable} solo recibe los órdenes de la lista blanca.
     */
    @Query("""
        select s from Sale s
        where ((:saleId is not null and s.id = :saleId)
               or (:saleId is null and (:q = '' or lower(s.actor) like :patron escape '!'
                  or lower(s.paymentMethod) like :patron escape '!')))
          and (:status = '' or
               (:status = 'ANULADA' and s.cancelled = true) or
               (:status = 'REGISTRADA' and s.cancelled = false))
          and (:payment = '' or s.paymentMethod = :payment)
          and (:desde is null or s.createdAt >= :desde)
          and (:hasta is null or s.createdAt < :hasta)
        """)
    Page<Sale> buscar(@Param("saleId") Long saleId,
                      @Param("q") String q,
                      @Param("patron") String patron,
                      @Param("status") String status,
                      @Param("payment") String payment,
                      @Param("desde") LocalDateTime desde,
                      @Param("hasta") LocalDateTime hasta,
                      Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select s from Sale s where s.id = :id")
    Optional<Sale> lockById(Long id);
}

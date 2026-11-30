package cl.emporio.repository;
import cl.emporio.model.SaleLine;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Collection;
import java.util.List;
public interface SaleLineRepository extends JpaRepository<SaleLine,Long> {
    /** Detalle y anulación: lote y producto resueltos junto con la línea. */
    @EntityGraph(attributePaths={"lot","lot.product"})
    List<SaleLine> findBySaleIdOrderByIdAsc(Long id);

    /**
     * Resumen de ventas: todas las líneas de las ventas del período en una sola
     * consulta con sus lotes y productos, para que el reporte no caiga en N+1.
     * La venta también se trae en el mismo {@code join} para agrupar por
     * {@code saleId} sin consultas adicionales.
     */
    @EntityGraph(attributePaths={"sale","lot","lot.product"})
    List<SaleLine> findBySaleIdInOrderByIdAsc(Collection<Long> saleIds);
}

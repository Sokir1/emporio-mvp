package cl.emporio.repository;
import cl.emporio.model.SaleLine;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
public interface SaleLineRepository extends JpaRepository<SaleLine,Long> {
    /** Detalle y anulación: lote y producto resueltos junto con la línea. */
    @EntityGraph(attributePaths={"lot","lot.product"})
    List<SaleLine> findBySaleIdOrderByIdAsc(Long id);
}

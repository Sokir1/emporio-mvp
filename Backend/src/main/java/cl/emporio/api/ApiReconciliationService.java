package cl.emporio.api;

import cl.emporio.model.Lot;
import cl.emporio.repository.LotRepository;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Auditoría de la invariante de stock: para cada lote, la suma de sus movimientos debe
 * coincidir con la existencia actual del lote.
 *
 * <p>La suma se calcula en una sola consulta agregada (sin cargar el historial completo en
 * memoria) y se compara contra todos los lotes. Una diferencia indica una escritura que no
 * dejó su movimiento correspondiente —por ejemplo, una modificación manual de la base de
 * datos— o un error en una operación de inventario.</p>
 */
@Service
public class ApiReconciliationService {

    private final LotRepository lots;
    private final EntityManager em;

    public ApiReconciliationService(LotRepository lots, EntityManager em) {
        this.lots = lots;
        this.em = em;
    }

    @Transactional(readOnly = true)
    public ApiDtos.Reconciliation reconciliation() {
        List<Lot> todos = lots.findAllByOrderByIdDesc();

        Map<Long, BigDecimal> sumas = new HashMap<>();
        List<Object[]> filas = em.createQuery(
            "select m.lot.id, sum(m.quantity) from Movement m group by m.lot.id", Object[].class)
            .getResultList();
        for (Object[] fila : filas) {
            sumas.put(((Number) fila[0]).longValue(), decimal(fila[1]));
        }

        List<ApiDtos.ReconciliationDiscrepancy> discrepancias = new ArrayList<>();
        for (Lot lote : todos) {
            BigDecimal movimientos = sumas.getOrDefault(lote.id, BigDecimal.ZERO);
            BigDecimal existencia = lote.quantity == null ? BigDecimal.ZERO : lote.quantity;
            if (existencia.compareTo(movimientos) != 0) {
                discrepancias.add(new ApiDtos.ReconciliationDiscrepancy(
                    lote.id,
                    lote.code,
                    lote.product.id,
                    lote.product.name,
                    existencia,
                    movimientos,
                    existencia.subtract(movimientos)));
            }
        }

        return new ApiDtos.Reconciliation(discrepancias.isEmpty(), todos.size(), List.copyOf(discrepancias));
    }

    private static BigDecimal decimal(Object valor) {
        if (valor == null) return BigDecimal.ZERO;
        if (valor instanceof BigDecimal decimal) return decimal;
        return new BigDecimal(valor.toString());
    }
}

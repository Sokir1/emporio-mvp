package cl.emporio.api;

import cl.emporio.repository.LotRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * Auditoría de la invariante de stock: para cada lote, la suma de sus movimientos debe
 * coincidir con la existencia actual del lote.
 *
 * <p>La comparación se resuelve con una sola consulta agregada
 * ({@link LotRepository#conciliacionPorLote()}), la misma que usa el reporte ejecutivo:
 * no se carga el historial completo en memoria ni se resuelven asociaciones EAGER. Una
 * diferencia indica una escritura que no dejó su movimiento correspondiente —por
 * ejemplo, una modificación manual de la base de datos— o un error en una operación de
 * inventario.</p>
 */
@Service
public class ApiReconciliationService {

    private final LotRepository lots;

    public ApiReconciliationService(LotRepository lots) {
        this.lots = lots;
    }

    @Transactional(readOnly = true)
    public ApiDtos.Reconciliation reconciliation() {
        List<Object[]> filas = lots.conciliacionPorLote();

        List<ApiDtos.ReconciliationDiscrepancy> discrepancias = new ArrayList<>();
        for (Object[] fila : filas) {
            BigDecimal movimientos = decimal(fila[6]);
            BigDecimal existencia = decimal(fila[5]);
            if (existencia.compareTo(movimientos) != 0) {
                discrepancias.add(new ApiDtos.ReconciliationDiscrepancy(
                    numero(fila[0]),
                    (String) fila[1],
                    numero(fila[2]),
                    (String) fila[3],
                    existencia,
                    movimientos,
                    existencia.subtract(movimientos)));
            }
        }

        return new ApiDtos.Reconciliation(discrepancias.isEmpty(), filas.size(),
            List.copyOf(discrepancias));
    }

    private static BigDecimal decimal(Object valor) {
        if (valor == null) return BigDecimal.ZERO;
        if (valor instanceof BigDecimal decimal) return decimal;
        return new BigDecimal(valor.toString());
    }

    private static Long numero(Object valor) {
        return valor == null ? null : ((Number) valor).longValue();
    }
}

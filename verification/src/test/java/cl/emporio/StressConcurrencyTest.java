package cl.emporio;

import cl.emporio.model.Lot;
import cl.emporio.model.Movement;
import cl.emporio.model.Product;
import cl.emporio.model.Sale;
import cl.emporio.model.SaleLine;
import cl.emporio.service.BusinessException;
import cl.emporio.service.InventoryService;
import cl.emporio.service.command.CancelSaleCommand;
import cl.emporio.service.command.ReceiveLotCommand;
import cl.emporio.service.command.SaleLineInput;
import cl.emporio.service.command.SellCommand;
import cl.emporio.service.command.TransferCommand;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pruebas de estrés con concurrencia real sobre H2 (no simulada con mocks).
 *
 * <p>Cada hilo del {@link ExecutorService} invoca el bean transaccional
 * {@link InventoryService} y, por lo tanto, abre su propia transacción y su
 * propia conexión. El test se ejecuta con {@code NOT_SUPPORTED} para que la
 * transacción de JUnit no envuelva la prueba: si la prueba corriera dentro de
 * una única transacción, los hilos no verían esos datos y las lecturas
 * posteriores no serían el estado realmente confirmado.</p>
 *
 * <p>La base de datos es independiente de la del resto de la suite
 * ({@code jdbc:h2:mem:emporio-stress}) y eleva {@code LOCK_TIMEOUT} a 10 s:
 * con el valor por omisión (1 s), una espera legítima por una fila bloqueada
 * podría confundirse con un deadlock. El pool se amplía para que los 20 hilos
 * del escenario mixto puedan tener conexión al mismo tiempo.</p>
 *
 * <p>Se imprimen líneas {@code STRESS|...} con las mediciones reales; son la
 * evidencia usada en {@code docs/CONCURRENCIA-Y-BENCHMARK.md}.</p>
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:emporio-stress;MODE=MariaDB;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
        "spring.datasource.hikari.maximum-pool-size=32"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("Estrés: concurrencia real, invariantes de stock y auditoría")
class StressConcurrencyTest extends DomainTestSupport {

    private static final BigDecimal UNO = BigDecimal.ONE;
    private static final BigDecimal CERO = BigDecimal.ZERO;

    /** 14 hilos: dentro del rango 12-16 pedido y par, para repartir los dos órdenes. */
    private static final int HILOS_VENTAS_CRUZADAS = 14;
    private static final int HILOS_ANULACION = 12;
    private static final int HILOS_MIXTOS = 20;

    private static final long ESPERA_MAXIMA_SEGUNDOS = 40;
    private static final long ESPERA_ARRANQUE_SEGUNDOS = 30;

    @Test
    @DisplayName("14 ventas cruzadas de dos productos multi-lote: sin deadlock, stock y auditoría exactos")
    void multiProductOppositeOrderHasNoDeadlockAndConservesStock() throws Exception {
        Product a = factory.product("CROSS-A", "kg", "Frutos secos", "1000");
        Product b = factory.product("CROSS-B", "kg", "Frutos secos", "2000");
        List<Lot> lotesA = List.of(
                factory.receipt(a, front, "CA-1", "10", hoy.plusDays(30)),
                factory.receipt(a, front, "CA-2", "10", hoy.plusDays(30)),
                factory.receipt(a, front, "CA-3", "10", hoy.plusDays(30)));
        List<Lot> lotesB = List.of(
                factory.receipt(b, front, "CB-1", "10", hoy.plusDays(30)),
                factory.receipt(b, front, "CB-2", "10", hoy.plusDays(30)),
                factory.receipt(b, front, "CB-3", "10", hoy.plusDays(30)));
        BigDecimal inicialA = total(lotesA);
        BigDecimal inicialB = total(lotesB);
        BigDecimal inicial = inicialA.add(inicialB);

        long inicio = System.nanoTime();
        List<Resultado<Sale>> resultados = enParalelo(HILOS_VENTAS_CRUZADAS, i -> {
            List<SaleLineInput> items = i % 2 == 0
                    ? List.of(new SaleLineInput(a.id, UNO),
                              new SaleLineInput(b.id, UNO))
                    : List.of(new SaleLineInput(b.id, UNO),
                              new SaleLineInput(a.id, UNO));
            return () -> inventory.sell(new SellCommand(front.id, items, "EFECTIVO", "cajera-" + i));
        });
        long ms = milisegundos(inicio);

        exigirSinTimeouts("ventas cruzadas", resultados);
        assertThat(fallos(resultados)).as("ventas cruzadas fallidas: %s", describir(resultados))
                .isEmpty();
        assertThat(resultados).hasSize(HILOS_VENTAS_CRUZADAS);

        List<Lot> restantesA = lots.findByProductIdOrderByIdAsc(a.id);
        List<Lot> restantesB = lots.findByProductIdOrderByIdAsc(b.id);
        for (Lot lote : unir(restantesA, restantesB)) {
            assertThat(lote.quantity.signum()).as("el lote %s no puede quedar negativo", lote.code)
                    .isGreaterThanOrEqualTo(0);
        }

        BigDecimal vendido = BigDecimal.ZERO;
        for (Resultado<Sale> resultado : resultados) {
            if (resultado.ok()) {
                for (SaleLine linea : lines.findBySaleIdOrderByIdAsc(resultado.valor().id)) {
                    vendido = vendido.add(linea.quantity);
                }
            }
        }
        BigDecimal restanteA = total(restantesA);
        BigDecimal restanteB = total(restantesB);
        BigDecimal restante = restanteA.add(restanteB);

        assertThat(vendido).as("unidades vendidas por los 14 hilos").isEqualByComparingTo("28");
        assertThat(restanteA).as("stock restante del producto A").isEqualByComparingTo("16");
        assertThat(restanteB).as("stock restante del producto B").isEqualByComparingTo("16");
        assertThat(inicial).as("initialTotal == soldTotal + remainingTotal")
                .isEqualByComparingTo(vendido.add(restante));

        Map<Long, BigDecimal> auditadoA = auditoriaPorLote(a.id);
        Map<Long, BigDecimal> auditadoB = auditoriaPorLote(b.id);
        for (Lot lote : restantesA) {
            assertThat(auditadoA.getOrDefault(lote.id, CERO))
                    .as("sum(movements.quantity) del lote A %s", lote.code)
                    .isEqualByComparingTo(lote.quantity);
        }
        for (Lot lote : restantesB) {
            assertThat(auditadoB.getOrDefault(lote.id, CERO))
                    .as("sum(movements.quantity) del lote B %s", lote.code)
                    .isEqualByComparingTo(lote.quantity);
        }
        assertThat(sumaMovimientos(movements.findByLotProductIdOrderByIdDesc(a.id)))
                .isEqualByComparingTo(restanteA);
        assertThat(sumaMovimientos(movements.findByLotProductIdOrderByIdDesc(b.id)))
                .isEqualByComparingTo(restanteB);

        System.out.println("STRESS|escenario=ventas-cruzadas"
                + "|hilos=" + HILOS_VENTAS_CRUZADAS
                + "|orden=A-B/B-A"
                + "|ventas_ok=" + resultados.stream().filter(resultado -> resultado.ok()).count()
                + "|timeouts=" + cuentaTimeouts(resultados)
                + "|errores=" + cuentaErrores(resultados)
                + "|inicial=" + inicial.toPlainString()
                + "|vendido=" + vendido.toPlainString()
                + "|restante=" + restante.toPlainString()
                + "|movimientos=" + (movements.findByLotProductIdOrderByIdDesc(a.id).size()
                        + movements.findByLotProductIdOrderByIdDesc(b.id).size())
                + "|ms=" + ms
                + "|ms_hilo_max=" + resultados.stream().mapToLong(r -> r.ms()).max().orElse(-1));
    }

    @Test
    @DisplayName("Anulación concurrente de la misma venta: gana una sola y restituye una sola vez")
    void concurrentDoubleCancellationRestoresStockOnce() throws Exception {
        Product producto = factory.product("CANCEL-C", "kg", "Frutos secos", "1500");
        List<Lot> iniciales = List.of(
                factory.receipt(producto, front, "CC-1", "2", hoy.plusDays(20)),
                factory.receipt(producto, front, "CC-2", "2", hoy.plusDays(20)),
                factory.receipt(producto, front, "CC-3", "2", hoy.plusDays(20)));
        BigDecimal inicial = total(iniciales);
        Sale venta = factory.sell(front, producto, "3", "cajera");
        List<SaleLine> tramos = lines.findBySaleIdOrderByIdAsc(venta.id);
        assertThat(tramos).as("la venta de 3 kg debe repartirse entre dos lotes").hasSize(2);

        long inicio = System.nanoTime();
        List<Resultado<String>> resultados = enParalelo(HILOS_ANULACION, i -> () -> {
            inventory.cancelSale(new CancelSaleCommand(venta.id, "Error de digitación", "supervisor-" + i));
            return "ANULADA";
        });
        long ms = milisegundos(inicio);

        exigirSinTimeouts("anulación concurrente", resultados);
        long anulacionesGanadoras = resultados.stream().filter(resultado -> resultado.ok()).count();
        assertThat(anulacionesGanadoras).as("exactamente una anulación puede ganar la carrera")
                .isEqualTo(1);
        List<Throwable> perdedoras = fallos(resultados);
        assertThat(perdedoras).as("las perdedoras deben fallar con BusinessException")
                .hasSize(HILOS_ANULACION - 1);
        assertThat(perdedoras).allSatisfy(error -> {
            assertThat(error).isInstanceOf(BusinessException.class);
            assertThat(error.getMessage()).contains("ya está anulada");
        });

        assertThat(sales.findById(venta.id).orElseThrow().cancelled).isTrue();
        List<Lot> despues = lots.findByProductIdOrderByIdAsc(producto.id);
        assertThat(despues).as("no se deben crear lotes al anular").hasSize(3);
        assertThat(total(despues)).as("el stock se restituye exactamente una vez")
                .isEqualByComparingTo(inicial);
        for (Lot lote : despues) {
            assertThat(lote.quantity).as("stock del lote %s tras la anulación", lote.code)
                    .isEqualByComparingTo("2");
            assertThat(lote.quantity.signum()).isGreaterThanOrEqualTo(0);
        }

        List<Movement> anulaciones = movements.findByLotProductIdOrderByIdDesc(producto.id).stream()
                .filter(movimiento -> "ANULACIÓN".equals(movimiento.kind))
                .toList();
        assertThat(anulaciones).as("una anulación por tramo, ni una más").hasSize(2);
        assertThat(sumaMovimientos(anulaciones)).isEqualByComparingTo("3");

        Map<Long, BigDecimal> auditado = auditoriaPorLote(producto.id);
        for (Lot lote : despues) {
            assertThat(auditado.getOrDefault(lote.id, CERO))
                    .as("sum(movements.quantity) del lote %s", lote.code)
                    .isEqualByComparingTo(lote.quantity);
        }
        List<Movement> todos = movements.findByLotProductIdOrderByIdDesc(producto.id);
        assertThat(todos.stream().filter(m -> "ENTRADA".equals(m.kind)).count()).isEqualTo(3);
        assertThat(todos.stream().filter(m -> "VENTA".equals(m.kind)).count()).isEqualTo(2);
        assertThat(sumaMovimientos(todos)).isEqualByComparingTo(inicial);

        System.out.println("STRESS|escenario=anulacion-concurrente"
                + "|hilos=" + HILOS_ANULACION
                + "|anulaciones_ok=" + anulacionesGanadoras
                + "|business_exception=" + perdedoras.size()
                + "|timeouts=" + cuentaTimeouts(resultados)
                + "|tramos=" + tramos.size()
                + "|stock_inicial=" + inicial.toPlainString()
                + "|stock_final=" + total(despues).toPlainString()
                + "|ms=" + ms
                + "|ms_hilo_max=" + resultados.stream().mapToLong(r -> r.ms()).max().orElse(-1));
    }

    @Test
    @DisplayName("Recepción, venta y traslado concurrentes conservan la auditoría de cada lote")
    void concurrentReceiveSellTransferConservesAuditInvariant() throws Exception {
        Product producto = factory.product("MIX-D", "kg", "Frutos secos", "1200");
        Lot frenteInicial = factory.receipt(producto, front, "MIX-F", "20", hoy.plusDays(30));
        Lot fondoInicial = factory.receipt(producto, back, "MIX-B", "20", hoy.plusDays(30));
        BigDecimal inicial = total(List.of(frenteInicial, fondoInicial));
        BigDecimal recibido = new BigDecimal("30");
        BigDecimal vendido = new BigDecimal("8");

        long inicio = System.nanoTime();
        List<Resultado<String>> resultados = enParalelo(HILOS_MIXTOS, i -> {
            if (i < 6) {
                int indice = i;
                return () -> {
                    inventory.receive(new ReceiveLotCommand(
                            producto.id,
                            indice % 2 == 0 ? front.id : back.id,
                            null,
                            "MIX-R-" + indice,
                            new BigDecimal("5"),
                            new BigDecimal("500"),
                            hoy,
                            hoy.plusDays(60),
                            "APTO",
                            "Recepción concurrente " + indice,
                            "bodeguero-" + indice));
                    return "RECEPCION";
                };
            }
            if (i < 14) {
                int indice = i;
                return () -> {
                    inventory.sell(new SellCommand(front.id,
                            List.of(new SaleLineInput(producto.id, UNO)),
                            "EFECTIVO", "cajera-" + indice));
                    return "VENTA";
                };
            }
            int indice = i;
            return () -> {
                inventory.transfer(new TransferCommand(frenteInicial.id, back.id, UNO,
                        "Traslado concurrente " + indice, "bodeguero-" + indice));
                return "TRASLADO";
            };
        });
        long ms = milisegundos(inicio);

        exigirSinTimeouts("operaciones mixtas", resultados);
        assertThat(fallos(resultados)).as("operaciones mixtas fallidas: %s", describir(resultados))
                .isEmpty();
        Map<String, Long> porTipo = resultados.stream()
                .filter(resultado -> resultado.ok())
                .collect(Collectors.groupingBy(r -> r.valor(), Collectors.counting()));
        assertThat(porTipo).containsEntry("RECEPCION", 6L)
                .containsEntry("VENTA", 8L)
                .containsEntry("TRASLADO", 6L);

        List<Lot> lotes = lots.findByProductIdOrderByIdAsc(producto.id);
        assertThat(lotes).as("2 lotes iniciales + 6 recepciones + 6 destinos de traslado").hasSize(14);
        for (Lot lote : lotes) {
            assertThat(lote.quantity.signum()).as("el lote %s no puede quedar negativo", lote.code)
                    .isGreaterThanOrEqualTo(0);
        }
        BigDecimal restante = total(lotes);
        assertThat(restante).as("initialTotal + receivedTotal - soldTotal == remainingTotal")
                .isEqualByComparingTo(inicial.add(recibido).subtract(vendido));
        assertThat(restante).isEqualByComparingTo("62");
        BigDecimal enFrente = total(lotes.stream()
                .filter(lote -> lote.location.id.equals(front.id)).toList());
        BigDecimal enFondo = total(lotes.stream()
                .filter(lote -> lote.location.id.equals(back.id)).toList());
        assertThat(enFrente).as("stock final en la sala de venta").isEqualByComparingTo("21");
        assertThat(enFondo).as("stock final en el resguardo").isEqualByComparingTo("41");

        Map<Long, BigDecimal> auditado = auditoriaPorLote(producto.id);
        for (Lot lote : lotes) {
            assertThat(auditado.getOrDefault(lote.id, CERO))
                    .as("sum(movements.quantity) del lote %s debe igualar lot.quantity", lote.code)
                    .isEqualByComparingTo(lote.quantity);
        }
        List<Movement> todos = movements.findByLotProductIdOrderByIdDesc(producto.id);
        assertThat(todos.stream().filter(m -> "ENTRADA".equals(m.kind)).count()).isEqualTo(8);
        assertThat(todos.stream().filter(m -> "VENTA".equals(m.kind)).count()).isEqualTo(8);
        assertThat(todos.stream().filter(m -> "TRASLADO SALIDA".equals(m.kind)).count()).isEqualTo(6);
        assertThat(todos.stream().filter(m -> "TRASLADO ENTRADA".equals(m.kind)).count()).isEqualTo(6);
        assertThat(sumaMovimientos(todos)).as("suma total de la auditoría").isEqualByComparingTo(restante);

        System.out.println("STRESS|escenario=mixto"
                + "|hilos=" + HILOS_MIXTOS
                + "|recepciones=6|ventas=8|traslados=6"
                + "|timeouts=" + cuentaTimeouts(resultados)
                + "|errores=" + cuentaErrores(resultados)
                + "|lotes=" + lotes.size()
                + "|movimientos=" + todos.size()
                + "|inicial=" + inicial.toPlainString()
                + "|recibido=" + recibido.toPlainString()
                + "|vendido=" + vendido.toPlainString()
                + "|restante=" + restante.toPlainString()
                + "|frente=" + enFrente.toPlainString()
                + "|fondo=" + enFondo.toPlainString()
                + "|ms=" + ms
                + "|ms_hilo_max=" + resultados.stream().mapToLong(r -> r.ms()).max().orElse(-1));
    }

    /**
     * Ejecuta {@code hilos} operaciones a la vez: todos esperan en una barrera y
     * salen juntos. La recolección tiene un límite global, de modo que un
     * deadlock aparece como timeout en vez de colgar la suite.
     */
    private <T> List<Resultado<T>> enParalelo(int hilos, IntFunction<Callable<T>> operaciones)
            throws InterruptedException {
        AtomicInteger numeracion = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(hilos, tarea -> {
            Thread hilo = new Thread(tarea, "stress-" + numeracion.incrementAndGet());
            hilo.setDaemon(true);
            return hilo;
        });
        CountDownLatch listos = new CountDownLatch(hilos);
        CountDownLatch salida = new CountDownLatch(1);
        List<Future<Resultado<T>>> futuros = new ArrayList<>(hilos);
        try {
            for (int i = 0; i < hilos; i++) {
                Callable<T> operacion = operaciones.apply(i);
                futuros.add(pool.submit(() -> {
                    listos.countDown();
                    salida.await();
                    long inicio = System.nanoTime();
                    try {
                        return new Resultado<>(operacion.call(), null, false, milisegundos(inicio));
                    } catch (Exception error) {
                        return new Resultado<>(null, error, false, milisegundos(inicio));
                    }
                }));
            }
            assertThat(listos.await(ESPERA_ARRANQUE_SEGUNDOS, TimeUnit.SECONDS))
                    .as("los %d hilos deben estar listos antes de la salida simultánea", hilos)
                    .isTrue();
            salida.countDown();

            List<Resultado<T>> resultados = new ArrayList<>(hilos);
            long limite = System.nanoTime() + TimeUnit.SECONDS.toNanos(ESPERA_MAXIMA_SEGUNDOS);
            for (Future<Resultado<T>> futuro : futuros) {
                long restante = TimeUnit.NANOSECONDS.toMillis(limite - System.nanoTime());
                try {
                    resultados.add(futuro.get(Math.max(restante, 0), TimeUnit.MILLISECONDS));
                } catch (TimeoutException timeout) {
                    futuro.cancel(true);
                    resultados.add(new Resultado<>(null, timeout, true,
                            ESPERA_MAXIMA_SEGUNDOS * 1000));
                } catch (ExecutionException error) {
                    resultados.add(new Resultado<>(null, error.getCause(), false, -1));
                }
            }
            return resultados;
        } finally {
            salida.countDown();
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    private static void exigirSinTimeouts(String escenario, List<? extends Resultado<?>> resultados) {
        assertThat(resultados).as("%s: ningún hilo puede quedar bloqueado (deadlock/timeout)", escenario)
                .allMatch(resultado -> !resultado.timeout());
    }

    private static List<Throwable> fallos(List<? extends Resultado<?>> resultados) {
        return resultados.stream()
                .filter(resultado -> !resultado.ok())
                .map(resultado -> resultado.error())
                .toList();
    }

    private static long cuentaTimeouts(List<? extends Resultado<?>> resultados) {
        return resultados.stream().filter(resultado -> resultado.timeout()).count();
    }

    private static long cuentaErrores(List<? extends Resultado<?>> resultados) {
        return resultados.stream().filter(resultado -> !resultado.ok() && !resultado.timeout()).count();
    }

    private static String describir(List<? extends Resultado<?>> resultados) {
        return resultados.stream()
                .filter(resultado -> !resultado.ok())
                .map(resultado -> resultado.timeout()
                        ? "TIMEOUT"
                        : resultado.error().getClass().getSimpleName() + ": " + resultado.error().getMessage())
                .distinct()
                .collect(Collectors.joining(" | "));
    }

    private static BigDecimal total(List<Lot> lotes) {
        return lotes.stream().map(lote -> lote.quantity).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static BigDecimal sumaMovimientos(List<Movement> movimientos) {
        return movimientos.stream().map(movimiento -> movimiento.quantity)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private Map<Long, BigDecimal> auditoriaPorLote(Long productoId) {
        Map<Long, BigDecimal> sumas = new HashMap<>();
        for (Movement movimiento : movements.findByLotProductIdOrderByIdDesc(productoId)) {
            sumas.merge(movimiento.lot.id, movimiento.quantity, BigDecimal::add);
        }
        return sumas;
    }

    private static List<Lot> unir(List<Lot> primeros, List<Lot> segundos) {
        List<Lot> todos = new ArrayList<>(primeros.size() + segundos.size());
        todos.addAll(primeros);
        todos.addAll(segundos);
        return todos;
    }

    private static long milisegundos(long inicioNanos) {
        return (System.nanoTime() - inicioNanos) / 1_000_000;
    }

    /** Resultado de una operación concurrente, con su error o su timeout. */
    private record Resultado<T>(T valor, Throwable error, boolean timeout, long ms) {
        boolean ok() {
            return error == null;
        }
    }
}

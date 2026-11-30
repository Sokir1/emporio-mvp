package cl.emporio.api;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Comportamiento interno del registro de idempotencia de ventas: reutilización,
 * vencimiento por TTL, tope de entradas, alcance por usuario y errores no cacheados.
 * El contrato HTTP se prueba en {@code web/ApiV1ContractTest}.
 */
@DisplayName("Registro en memoria de idempotencia de ventas")
class IdempotenciaVentasTest {

    @Test
    @DisplayName("La misma clave devuelve la respuesta guardada y no vuelve a ejecutar la venta")
    void mismaClaveReutilizaLaRespuesta() {
        IdempotenciaVentas idempotencia = new IdempotenciaVentas(Duration.ofHours(1), 100);
        AtomicInteger ejecuciones = new AtomicInteger();

        ResponseEntity<ApiDtos.SaleSummary> primera = idempotencia.ejecutar("vendedor", "clave-1",
            () -> {
                ejecuciones.incrementAndGet();
                return creada(1);
            });
        ResponseEntity<ApiDtos.SaleSummary> repetida = idempotencia.ejecutar("vendedor", "clave-1",
            () -> {
                ejecuciones.incrementAndGet();
                return creada(2);
            });

        assertThat(repetida).isSameAs(primera);
        assertThat(ejecuciones).hasValue(1);
    }

    @Test
    @DisplayName("Sin clave cada llamada ejecuta la venta: el comportamiento actual no cambia")
    void sinClaveSiempreEjecuta() {
        IdempotenciaVentas idempotencia = new IdempotenciaVentas(Duration.ofHours(1), 100);
        AtomicInteger ejecuciones = new AtomicInteger();

        idempotencia.ejecutar("vendedor", null, () -> {
            ejecuciones.incrementAndGet();
            return creada(ejecuciones.get());
        });
        idempotencia.ejecutar("vendedor", "   ", () -> {
            ejecuciones.incrementAndGet();
            return creada(ejecuciones.get());
        });

        assertThat(ejecuciones).hasValue(2);
    }

    @Test
    @DisplayName("La misma clave usada por dos usuarios no comparte la respuesta")
    void laClaveSeAcotaAlUsuario() {
        IdempotenciaVentas idempotencia = new IdempotenciaVentas(Duration.ofHours(1), 100);
        AtomicInteger ejecuciones = new AtomicInteger();

        idempotencia.ejecutar("vendedor-1", "clave-compartida", () -> {
            ejecuciones.incrementAndGet();
            return creada(1);
        });
        idempotencia.ejecutar("vendedor-2", "clave-compartida", () -> {
            ejecuciones.incrementAndGet();
            return creada(2);
        });

        assertThat(ejecuciones).hasValue(2);
    }

    @Test
    @DisplayName("Una clave vencida vuelve a ejecutar la venta")
    void unaClaveVencidaSeVuelveAEjecutar() throws InterruptedException {
        IdempotenciaVentas idempotencia = new IdempotenciaVentas(Duration.ofMillis(30), 100);
        AtomicInteger ejecuciones = new AtomicInteger();

        idempotencia.ejecutar("vendedor", "clave-ttl", () -> {
            ejecuciones.incrementAndGet();
            return creada(1);
        });
        Thread.sleep(120);
        idempotencia.ejecutar("vendedor", "clave-ttl", () -> {
            ejecuciones.incrementAndGet();
            return creada(2);
        });

        assertThat(ejecuciones).hasValue(2);
    }

    @Test
    @DisplayName("Al llegar al tope se descarta la entrada completada más antigua")
    void elTopeDescartaLaEntradaMasAntigua() throws InterruptedException {
        IdempotenciaVentas idempotencia = new IdempotenciaVentas(Duration.ofHours(1), 2);
        AtomicInteger ejecucionesA = new AtomicInteger();

        idempotencia.ejecutar("vendedor", "a", () -> {
            ejecucionesA.incrementAndGet();
            return creada(1);
        });
        Thread.sleep(10);
        idempotencia.ejecutar("vendedor", "b", () -> creada(2));
        Thread.sleep(10);
        idempotencia.ejecutar("vendedor", "c", () -> creada(3));
        // "a" era la más antigua y fue descartada: la clave se ejecuta de nuevo.
        idempotencia.ejecutar("vendedor", "a", () -> {
            ejecucionesA.incrementAndGet();
            return creada(4);
        });

        assertThat(ejecucionesA).hasValue(2);
    }

    @Test
    @DisplayName("Una venta que falla no queda cacheada bajo la clave")
    void unFalloNoQuedaCacheado() {
        IdempotenciaVentas idempotencia = new IdempotenciaVentas(Duration.ofHours(1), 100);
        AtomicInteger ejecuciones = new AtomicInteger();

        assertThatThrownBy(() ->
                idempotencia.ejecutar("vendedor", "clave-error", () -> {
                    ejecuciones.incrementAndGet();
                    throw new IllegalStateException("falló la venta");
                }))
            .isInstanceOf(IllegalStateException.class);

        ResponseEntity<ApiDtos.SaleSummary> respuesta = idempotencia.ejecutar("vendedor", "clave-error",
            () -> {
                ejecuciones.incrementAndGet();
                return creada(1);
            });

        assertThat(respuesta.getStatusCode().value()).isEqualTo(201);
        assertThat(ejecuciones).hasValue(2);
    }

    @Test
    @DisplayName("Cien ventas fallidas no dejan ninguna entrada registrada")
    void cienVentasFallidasNoDejanEntradas() {
        IdempotenciaVentas idempotencia = new IdempotenciaVentas(Duration.ofHours(1), 100);

        for (int i = 0; i < 100; i++) {
            String clave = "clave-fallida-" + i;
            assertThatThrownBy(() -> idempotencia.ejecutar("vendedor", clave, () -> {
                throw new IllegalStateException("falló la venta");
            }))
                .isInstanceOf(IllegalStateException.class);
        }

        assertThat(idempotencia.entradasRegistradas()).isZero();
    }

    @Test
    @DisplayName("Dos peticiones simultáneas con la misma clave ejecutan una sola venta")
    void dosPeticionesSimultaneasEjecutanUnaSolaVenta() throws Exception {
        IdempotenciaVentas idempotencia = new IdempotenciaVentas(Duration.ofHours(1), 100);
        AtomicInteger ejecuciones = new AtomicInteger();
        CountDownLatch inicio = new CountDownLatch(1);
        ExecutorService hilos = Executors.newFixedThreadPool(2);
        try {
            Future<ResponseEntity<ApiDtos.SaleSummary>> primera = hilos.submit(() -> {
                inicio.await();
                return idempotencia.ejecutar("vendedor", "clave-simultanea", () -> {
                    ejecuciones.incrementAndGet();
                    try {
                        Thread.sleep(100);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                    return creada(1);
                });
            });
            Future<ResponseEntity<ApiDtos.SaleSummary>> segunda = hilos.submit(() -> {
                inicio.await();
                return idempotencia.ejecutar("vendedor", "clave-simultanea", () -> {
                    ejecuciones.incrementAndGet();
                    return creada(2);
                });
            });

            inicio.countDown();
            assertThat(segunda.get(5, TimeUnit.SECONDS)).isSameAs(primera.get(5, TimeUnit.SECONDS));
            assertThat(ejecuciones).hasValue(1);
        } finally {
            hilos.shutdownNow();
        }
    }

    private static ResponseEntity<ApiDtos.SaleSummary> creada(long id) {
        return ResponseEntity.status(HttpStatus.CREATED).body(new ApiDtos.SaleSummary(
            id, LocalDateTime.now(), "vendedor", "EFECTIVO", new BigDecimal("1000"), false, null));
    }
}

package cl.emporio;

import cl.emporio.model.Lot;
import cl.emporio.model.Sale;
import cl.emporio.service.BusinessClock;
import cl.emporio.service.BusinessException;
import cl.emporio.service.InventoryService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Pruebas de vencimiento con un {@code BusinessClock} de fecha fija. Confirman las
 * dos orillas de la regla: un lote que vence hoy todavía se vende; uno que venció
 * ayer ya está bloqueado. Son deterministas aunque se ejecuten en otro día real.
 */
@Import(LotExpirationTest.RelojFijo.class)
@DisplayName("Vencimiento de lotes con reloj de negocio fijo")
class LotExpirationTest extends DomainTestSupport {

    private static final LocalDate DIA_FIJO = LocalDate.of(2026, 5, 20);

    @TestConfiguration
    static class RelojFijo {
        @Bean
        @Primary
        BusinessClock relojDeNegocioFijo() {
            ZoneId zone = BusinessClock.ZONA;
            Instant instant = DIA_FIJO.atTime(10, 0).atZone(zone).toInstant();
            return new BusinessClock(Clock.fixed(instant, zone));
        }
    }

    @Test
    @DisplayName("El dominio, el servicio y las consultas usan la fecha fija del reloj de negocio")
    void elRelojFijoGobiernaLaFechaDelDominio() {
        assertThat(clock.today()).isEqualTo(DIA_FIJO);
        assertThat(hoy).isEqualTo(DIA_FIJO);
    }

    @Test
    @DisplayName("Un lote que vence hoy todavía es vendible")
    void loteQueVenceHoySigueSiendoVendible() {
        Lot lote = factory.receipt(product, front, "VENCE-HOY", "2", hoy);

        assertThat(lote.isExpired(hoy)).isFalse();
        assertThat(InventoryService.available(lote, hoy)).isTrue();

        Sale venta = factory.sell(front, product, "1");

        assertThat(venta.total).isEqualByComparingTo("1001");
        assertThat(lots.findById(lote.id).orElseThrow().quantity).isEqualByComparingTo("1");
    }

    @Test
    @DisplayName("Un lote que venció ayer está vencido y no se puede vender")
    void loteQueVenceAyerEstaVencidoYNoSeVende() {
        Lot lote = factory.receipt(product, front, "VENCE-AYER", "2", hoy.plusDays(2));
        lote.expiresOn = hoy.minusDays(1);
        lots.flush();

        assertThat(lote.isExpired(hoy)).isTrue();
        assertThat(InventoryService.available(lote, hoy)).isFalse();

        assertThatThrownBy(() -> factory.sell(front, product, "1"))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("Stock insuficiente");
        assertThat(queries.stock("", "", "").get(0).available()).isEqualByComparingTo("0");
        assertThat(lots.findById(lote.id).orElseThrow().quantity).isEqualByComparingTo("2");
    }

    @Test
    @DisplayName("La recepción rechaza un lote que ya venció según el reloj fijo")
    void recepcionRechazaVencidoSegunRelojFijo() {
        assertThatThrownBy(() -> factory.receipt(product, front, "YA-VENCIDO", "1", hoy.minusDays(1)))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("vencido");
    }
}

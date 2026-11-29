package cl.emporio.web;

import cl.emporio.service.BusinessClock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.TimeZone;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * El reloj de negocio fija la zona America/Santiago y, en pruebas, acepta un
 * {@code Clock} fijo para que las reglas de vencimiento no dependan del día real.
 */
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("Reloj de negocio")
class BusinessClockTest {

    private static final ZoneId SANTIAGO = ZoneId.of("America/Santiago");

    @Autowired private BusinessClock clock;

    @Test
    @DisplayName("Un Clock fijo determina today() y now() sin tocar la zona por defecto")
    void aceptaUnRelojFijo() {
        LocalDate fijo = LocalDate.of(2026, 5, 20);
        BusinessClock conRelojFijo = new BusinessClock(
            java.time.Clock.fixed(fijo.atTime(10, 0).atZone(SANTIAGO).toInstant(), SANTIAGO));

        assertThat(conRelojFijo.today()).isEqualTo(fijo);
        assertThat(conRelojFijo.now().toLocalDate()).isEqualTo(fijo);
    }

    @Test
    @DisplayName("today() y now() usan la zona America/Santiago")
    void usaLaZonaDeSantiago() {
        LocalDateTime referencia = LocalDateTime.now(SANTIAGO);

        assertThat(clock.today()).isEqualTo(referencia.toLocalDate());
        assertThat(clock.today()).isEqualTo(LocalDate.now(SANTIAGO));
        assertThat(Duration.between(clock.now(), referencia).abs())
            .isLessThan(Duration.ofSeconds(5));
        assertThat(clock.now().toLocalDate()).isEqualTo(clock.today());
    }

    @Test
    @DisplayName("El reloj no depende de la zona horaria por defecto de la JVM")
    void noDependeDeLaZonaPorDefecto() {
        TimeZone original = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Kiritimati"));
            LocalDateTime referencia = LocalDateTime.now(SANTIAGO);

            assertThat(clock.today()).isEqualTo(referencia.toLocalDate());
            assertThat(Duration.between(clock.now(), referencia).abs())
                .isLessThan(Duration.ofSeconds(5));
        } finally {
            TimeZone.setDefault(original);
        }
    }
}

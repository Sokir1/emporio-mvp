package cl.emporio.service;
import org.springframework.stereotype.Component;
import java.time.*;
import java.util.Objects;

/**
 * Reloj de negocio de la aplicación. La zona America/Santiago es la única fuente
 * de "hoy" y "ahora" para las reglas de stock, vencimientos y auditoría.
 *
 * <p>El constructor que recibe un {@code Clock} permite fijar la fecha en pruebas
 * sin tocar el reloj del sistema; en producción Spring usa el constructor sin
 * argumentos.</p>
 */
@Component
public class BusinessClock {
    public static final ZoneId ZONA = ZoneId.of("America/Santiago");
    private final Clock clock;

    public BusinessClock() { this(Clock.system(ZONA)); }

    public BusinessClock(Clock clock) { this.clock = Objects.requireNonNull(clock, "clock"); }

    public LocalDate today() { return LocalDate.now(clock); }
    public LocalDateTime now() { return LocalDateTime.now(clock); }
}

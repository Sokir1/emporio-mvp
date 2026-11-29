package cl.emporio.service.command;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Venta completa: ubicación, líneas solicitadas, medio de pago y actor. */
public record SellCommand(Long locationId, List<SaleLineInput> items, String payment, String actor) {

    public SellCommand {
        // Copia defensiva: una venta no debe cambiar aunque el llamador mute su lista.
        items = items == null ? null : Collections.unmodifiableList(new ArrayList<>(items));
    }
}

package cl.emporio.security;

import cl.emporio.web.CorrelationIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.function.Supplier;

/**
 * Resuelve el identificador de correlación de la petición para los mensajes de error y la
 * auditoría.
 *
 * <p>El orden es deliberado:</p>
 * <ol>
 *   <li>el atributo de petición que deja {@link CorrelationIdFilter}, la fuente real en
 *       esta aplicación;</li>
 *   <li>las claves {@code requestId} o {@code traceId} del atributo/MDC, para no acoplarse
 *       si mañana cambia el filtro;</li>
 *   <li>un bean {@link Supplier} opcional (por si otra tarea registra uno).</li>
 * </ol>
 *
 * <p>Si no hay identificador simplemente devuelve {@code null}: la interfaz muestra el
 * mensaje amable sin referencia y no se rompe nada.</p>
 */
@Component
public class IdentificadorPeticion {

    private static final Logger log = LoggerFactory.getLogger(IdentificadorPeticion.class);
    private static final int MAX = 64;

    private final Supplier<String> proveedorOpcional;

    public IdentificadorPeticion(ObjectProvider<Supplier<String>> proveedores) {
        this.proveedorOpcional = proveedores.orderedStream().findFirst().orElse(null);
    }

    public String obtener(HttpServletRequest request) {
        if (request != null) {
            String delFiltro = limpiar(texto(request.getAttribute(CorrelationIdFilter.ATRIBUTO_REQUEST_ID)));
            if (delFiltro != null) return delFiltro;
            for (String clave : new String[]{"requestId", "traceId"}) {
                String valor = limpiar(texto(request.getAttribute(clave)));
                if (valor != null) return valor;
            }
        }
        String delMdc = limpiar(MDC.get(CorrelationIdFilter.MDC_REQUEST_ID));
        if (delMdc != null) return delMdc;
        for (String clave : new String[]{"requestId", "traceId"}) {
            String valor = limpiar(MDC.get(clave));
            if (valor != null) return valor;
        }
        if (proveedorOpcional != null) {
            try {
                return limpiar(proveedorOpcional.get());
            } catch (RuntimeException ex) {
                log.debug("El proveedor opcional de requestId falló; se continúa sin identificador", ex);
            }
        }
        return null;
    }

    private static String texto(Object valor) {
        return valor instanceof String texto && !texto.isBlank() ? texto : null;
    }

    private static String limpiar(String valor) {
        if (valor == null) return null;
        String limpio = valor.trim().replaceAll("[^A-Za-z0-9._:-]", "");
        if (limpio.isBlank()) return null;
        return limpio.length() > MAX ? limpio.substring(0, MAX) : limpio;
    }
}

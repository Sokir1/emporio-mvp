package cl.emporio.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.View;
import org.thymeleaf.spring6.view.ThymeleafViewResolver;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Página propia de seguridad (403 / cuenta bloqueada) renderizada desde los manejadores
 * de Spring Security, que se ejecutan antes de que participe el controlador MVC. Por eso
 * se resuelve la vista Thymeleaf directamente y se mantiene el código de estado HTTP real
 * (el 403 no se convierte en una redirección).
 */
@Component
public class PaginaSeguridad {

    private static final Logger log = LoggerFactory.getLogger(PaginaSeguridad.class);
    private static final Locale ES_CL = Locale.forLanguageTag("es-CL");

    private final ObjectProvider<ThymeleafViewResolver> vistas;
    private final IdentificadorPeticion identificador;

    public PaginaSeguridad(ObjectProvider<ThymeleafViewResolver> vistas, IdentificadorPeticion identificador) {
        this.vistas = vistas;
        this.identificador = identificador;
    }

    public void render(HttpServletRequest request, HttpServletResponse response, int estado,
                       String titulo, String mensaje, String detalle) throws IOException {
        try {
            response.setStatus(estado);
            response.setContentType("text/html;charset=UTF-8");
            Map<String, Object> modelo = new LinkedHashMap<>();
            modelo.put("titulo", titulo);
            modelo.put("mensaje", mensaje);
            modelo.put("detalle", detalle);
            modelo.put("requestId", identificador.obtener(request));
            ThymeleafViewResolver resolver = vistas.getIfAvailable();
            if (resolver == null) throw new IllegalStateException("No hay resolvedor de vistas Thymeleaf disponible");
            View vista = resolver.resolveViewName("seguridad", ES_CL);
            if (vista == null) throw new IllegalStateException("No se encontró la plantilla 'seguridad'");
            vista.render(modelo, request, response);
        } catch (Exception ex) {
            log.error("No se pudo renderizar la página de seguridad; se usa el respaldo en texto", ex);
            respaldo(response, estado, titulo, mensaje);
        }
    }

    private static void respaldo(HttpServletResponse response, int estado, String titulo, String mensaje) throws IOException {
        try {
            if (response.isCommitted()) return;
            response.reset();
            response.setStatus(estado);
            response.setContentType("text/html;charset=UTF-8");
            response.getWriter().write("<!DOCTYPE html><html lang=\"es\"><head><meta charset=\"utf-8\"><title>"
                + escapar(titulo) + " · Emporio</title></head><body><h1>" + escapar(titulo)
                + "</h1><p>" + escapar(mensaje) + "</p><p><a href=\"/\">Volver al inicio</a></p></body></html>");
            response.getWriter().flush();
        } catch (IOException ex) {
            log.debug("La respuesta ya estaba comprometida; no se pudo escribir el respaldo", ex);
        }
    }

    private static String escapar(String valor) {
        if (valor == null) return "";
        return valor.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replace("'", "&#39;");
    }
}

package cl.emporio.controller;

import cl.emporio.repository.UserRepository;
import cl.emporio.security.IdentificadorPeticion;
import cl.emporio.service.*;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.security.core.Authentication;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.ModelAndView;
import java.time.format.DateTimeFormatter;
import java.time.*;
import java.math.*;
import java.util.*;

/**
 * Mensajes de error amables y centralizados. Las excepciones técnicas se registran en el
 * log del servidor, pero la página solo muestra un texto comprensible; nunca una traza ni
 * detalles de SQL. Si existe un identificador de petición (atributo de
 * {@code CorrelationIdFilter}, MDC o el {@code Supplier<String>} opcional que puede
 * registrar otra tarea) se agrega como referencia para correlacionar el reclamo con el
 * log. Las excepciones no previstas (500) las registra
 * {@code cl.emporio.web.ErrorLoggingAdvice}, que comparte el mismo requestId.
 */
@ControllerAdvice
public class WebAdvice {
    private static final Logger log = LoggerFactory.getLogger(WebAdvice.class);

    private final UserRepository users;
    private final BusinessClock clock;
    private final IdentificadorPeticion identificador;

    public WebAdvice(UserRepository users, BusinessClock clock, IdentificadorPeticion identificador) {
        this.users = users;
        this.clock = clock;
        this.identificador = identificador;
    }

    @InitBinder public void forms(WebDataBinder binder) { binder.initDirectFieldAccess(); }
    @ModelAttribute("userDisplay") public String userDisplay(Authentication auth) {
        if (auth==null) return "";
        return users.findByUsernameIgnoreCase(auth.getName()).map(u->u.displayName).orElse(auth.getName());
    }
    @ModelAttribute("today") public LocalDate today() { return clock.today(); }
    @ModelAttribute("format") public DisplayFormat format() { return new DisplayFormat(); }
    @ModelAttribute("categories") public List<String> categories() { return InventoryService.CATEGORIES; }
    @ModelAttribute("currentPath") public String path(HttpServletRequest request) { return request.getRequestURI(); }

    @ExceptionHandler(BusinessException.class)
    public ModelAndView business(BusinessException ex,HttpServletRequest request) {
        return errorPage(ex.getMessage(),HttpStatus.UNPROCESSABLE_ENTITY,request);
    }
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ModelAndView conflict(DataIntegrityViolationException ex,HttpServletRequest request) {
        log.warn("Conflicto de datos en {}: {}", request.getRequestURI(), ex.getMostSpecificCause().getMessage());
        return errorPage("No se pudo guardar: verifica los valores y que el código o nombre no esté repetido.",HttpStatus.CONFLICT,request);
    }
    @ExceptionHandler(ErrorResponseException.class)
    public ModelAndView responseStatus(ErrorResponseException ex,HttpServletRequest request) {
        return errorPage(mensajeAmable(ex.getStatusCode()),ex.getStatusCode(),request);
    }
    /*
     * Las excepciones no previstas (500) las registra cl.emporio.web.ErrorLoggingAdvice,
     * de la tarea de observabilidad, con el mismo requestId de CorrelationIdFilter. No se
     * duplica aquí un manejador genérico para no competir por la misma excepción: este
     * advice se queda con los errores de negocio y los que ya traen un estado HTTP.
     */

    private ModelAndView errorPage(String message,HttpStatusCode status,HttpServletRequest request) {
        String requestId=identificador.obtener(request);
        String texto=message==null || message.isBlank()
            ? "Vuelve a intentarlo o revisa que la dirección sea correcta."
            : message;
        if (requestId!=null && !texto.contains(requestId)) texto=texto+" Referencia: "+requestId+".";
        ModelAndView view=new ModelAndView("error"); view.setStatus(status);
        view.addObject("message",texto);
        view.addObject("title",titulo(status));
        view.addObject("status","ERROR "+status.value());
        view.addObject("requestId",requestId);
        view.addObject("currentPath",request.getRequestURI()); view.addObject("today",clock.today());
        view.addObject("format",new DisplayFormat());
        String name=request.getUserPrincipal()==null ? "" : request.getUserPrincipal().getName();
        view.addObject("userDisplay",users.findByUsernameIgnoreCase(name).map(u->u.displayName).orElse(name));
        return view;
    }

    private static String titulo(HttpStatusCode status) {
        if (status.value()==404) return "No encontramos la página";
        if (status.value()==403) return "Acceso denegado";
        if (status.is5xxServerError()) return "Algo salió mal";
        return "Revisar operación";
    }

    private static String mensajeAmable(HttpStatusCode status) {
        if (status.value()==404) return "No encontramos lo que buscabas. Vuelve a intentarlo o revisa que la dirección sea correcta.";
        if (status.value()==405) return "Esa acción no está permitida en esta dirección.";
        if (status.value()==403) return "No tienes permiso para hacer esto.";
        if (status.value()==401) return "Tu sesión terminó. Vuelve a ingresar.";
        if (status.is5xxServerError()) return "Ocurrió un problema inesperado. Vuelve a intentarlo; si persiste, avisa a quien administra el sistema.";
        return "No pudimos completar la acción. Revisa los datos e inténtalo otra vez.";
    }

    public static class DisplayFormat {
        public String qty(BigDecimal value) { return value==null ? "0" : value.stripTrailingZeros().toPlainString().replace('.',','); }
        public String money(BigDecimal value) {
            return "$"+java.text.NumberFormat.getIntegerInstance(Locale.forLanguageTag("es-CL")).format(value==null ? BigDecimal.ZERO : value.setScale(0,RoundingMode.HALF_UP));
        }
        public String date(LocalDate date) { return date==null ? "Sin vencimiento" : date.format(DateTimeFormatter.ofPattern("dd MMM yyyy",Locale.forLanguageTag("es-CL"))); }
        public String time(LocalDateTime time) { return time.format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")); }
        public String day(LocalDate day) { return day.format(DateTimeFormatter.ofPattern("EEE",Locale.forLanguageTag("es-CL"))); }
    }
}

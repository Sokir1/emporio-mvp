package cl.emporio.web;

import cl.emporio.controller.WebAdvice;
import cl.emporio.service.BusinessClock;
import cl.emporio.service.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.ModelAndView;

/**
 * Último recurso para excepciones no controladas: las registra con el
 * requestId y presenta la vista de error existente con un mensaje amable.
 *
 * <p>Menor prioridad que {@link WebAdvice}: {@code BusinessException} y los
 * conflictos de integridad siguen resolviéndose allí con su status real. Este
 * advice solo recibe lo que antes terminaba en un 500 sin trazabilidad.</p>
 *
 * <p>No registra cuerpos, parámetros ni la query string; tampoco expone el
 * mensaje técnico al usuario (evita filtrar detalles internos).</p>
 */
@ControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE)
public class ErrorLoggingAdvice {

    private static final Logger log = LoggerFactory.getLogger(ErrorLoggingAdvice.class);

    private final BusinessClock reloj;
    private final WebAdvice webAdvice;

    public ErrorLoggingAdvice(BusinessClock reloj, WebAdvice webAdvice) {
        this.reloj = reloj;
        this.webAdvice = webAdvice;
    }

    /**
     * Un parámetro de ruta o query con el tipo equivocado (por ejemplo
     * {@code /productos/no-es-un-numero}) es un error del cliente: 400, no 500.
     * Se declara explícito porque el envoltorio de la conversión no siempre
     * implementa {@link ErrorResponse}.
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ModelAndView parametroInvalido(MethodArgumentTypeMismatchException ex, HttpServletRequest request) {
        registrar(request, HttpStatus.BAD_REQUEST.value(), ex, false);
        ModelAndView vista = new ModelAndView("error");
        vista.setStatus(HttpStatus.BAD_REQUEST);
        vista.addObject("currentPath", request.getRequestURI());
        vista.addObject("today", reloj.today());
        vista.addObject("format", new WebAdvice.DisplayFormat());
        String nombre = request.getUserPrincipal() == null ? "" : request.getUserPrincipal().getName();
        vista.addObject("userDisplay", nombre);
        return vista;
    }

    @ExceptionHandler(Exception.class)
    public ModelAndView errorNoControlado(Exception ex, HttpServletRequest request) {
        /*
         * Red de seguridad de orden: Spring resuelve por el primer @ControllerAdvice
         * que tenga un método compatible. Si por el orden de escaneo este advice
         * quedara antes que WebAdvice, delegamos en el manejador de negocio
         * existente en lugar de reimplementarlo. En el orden normal este bloque
         * no se ejecuta.
         */
        if (ex instanceof BusinessException negocio) {
            registrar(request, HttpStatus.UNPROCESSABLE_ENTITY.value(), ex, false);
            return webAdvice.business(negocio, request);
        }
        if (ex instanceof DataIntegrityViolationException conflicto) {
            registrar(request, HttpStatus.CONFLICT.value(), ex, false);
            return webAdvice.conflict(conflicto, request);
        }

        HttpStatusCode estado = ex instanceof ErrorResponse error
                ? error.getStatusCode()
                : HttpStatus.INTERNAL_SERVER_ERROR;
        int codigo = estado.value();
        registrar(request, codigo, ex, codigo >= 500);

        ModelAndView vista = new ModelAndView("error");
        vista.setStatus(estado);
        // La plantilla ya trae el texto amable por defecto ("No pudimos completar la
        // acción." + "Vuelve a intentarlo o revisa que la dirección sea correcta."),
        // así que no se sobreescribe: evita mensajes distintos para el mismo estado.
        vista.addObject("currentPath", request.getRequestURI());
        vista.addObject("today", reloj.today());
        vista.addObject("format", new WebAdvice.DisplayFormat());
        String nombre = request.getUserPrincipal() == null ? "" : request.getUserPrincipal().getName();
        vista.addObject("userDisplay", nombre);
        return vista;
    }

    private void registrar(HttpServletRequest request, int status, Exception ex, boolean conTraza) {
        String requestId = MDC.get(CorrelationIdFilter.MDC_REQUEST_ID);
        if (requestId == null) {
            requestId = (String) request.getAttribute(CorrelationIdFilter.ATRIBUTO_REQUEST_ID);
        }
        String usuario = (String) request.getAttribute(UsuarioMdcFilter.ATRIBUTO_USUARIO);
        String usuarioLog = usuario == null ? "-" : usuario;
        String requestIdLog = requestId == null ? "-" : requestId;

        if (conTraza) {
            log.error("Error no controlado requestId={} usuario={} metodo={} ruta={} status={} tipo={}",
                    requestIdLog, usuarioLog, request.getMethod(), request.getRequestURI(), status,
                    ex.getClass().getSimpleName(), ex);
        } else {
            log.warn("Error de petición requestId={} usuario={} metodo={} ruta={} status={} tipo={}",
                    requestIdLog, usuarioLog, request.getMethod(), request.getRequestURI(), status,
                    ex.getClass().getSimpleName());
        }
    }
}

package cl.emporio.api;

import cl.emporio.service.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

/**
 * Errores de la API REST en formato RFC 7807 ({@code application/problem+json}).
 *
 * <p>Se limita al paquete {@code cl.emporio.api} y corre con máxima precedencia para que
 * los advice de las pantallas MVC ({@code WebAdvice}, {@code ErrorLoggingAdvice}) no
 * intercepten una petición JSON y devuelvan HTML. El cuerpo conserva las propiedades
 * estándar de {@link ProblemDetail} ({@code type}, {@code title}, {@code status},
 * {@code detail}, {@code instance}) y agrega {@code error} con un código estable para los
 * clientes.</p>
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(basePackages = "cl.emporio.api")
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    private static final MediaType PROBLEM_JSON = MediaType.valueOf("application/problem+json");

    /** Una regla de negocio del inventario no se cumple (equivale al 422 de las pantallas). */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ProblemDetail> reglaDeNegocio(BusinessException ex, HttpServletRequest request) {
        return respuesta(HttpStatus.UNPROCESSABLE_ENTITY, "regla_negocio",
            "Regla de negocio incumplida", ex.getMessage(), request);
    }

    /** Recurso pedido por identificador que no existe. */
    @ExceptionHandler({RecursoNoEncontradoException.class, NoSuchElementException.class})
    public ResponseEntity<ProblemDetail> noEncontrado(RuntimeException ex, HttpServletRequest request) {
        return respuesta(HttpStatus.NOT_FOUND, "recurso_no_encontrado",
            "Recurso no encontrado", ex.getMessage(), request);
    }

    /** Choque con una restricción única de la base de datos. */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ProblemDetail> conflictoDeDatos(DataIntegrityViolationException ex,
                                                          HttpServletRequest request) {
        log.warn("Conflicto de datos en la API {}: {}", request.getRequestURI(),
            ex.getMostSpecificCause().getMessage());
        return respuesta(HttpStatus.CONFLICT, "conflicto",
            "Conflicto de datos",
            "No se pudo guardar: verifica que el código o nombre no esté repetido.", request);
    }

    /** Conflicto explícito de la API (por ejemplo, una operación incompatible con el estado). */
    @ExceptionHandler(ConflictoException.class)
    public ResponseEntity<ProblemDetail> conflicto(ConflictoException ex, HttpServletRequest request) {
        return respuesta(HttpStatus.CONFLICT, "conflicto", "Conflicto de datos", ex.getMessage(), request);
    }

    /** Error de validación de un {@code @RequestBody} anotado con {@code @Valid}. */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> validacionDelCuerpo(MethodArgumentNotValidException ex,
                                                             HttpServletRequest request) {
        List<Map<String, String>> errores = new ArrayList<>();
        ex.getBindingResult().getFieldErrors().forEach(error -> errores.add(campo(
            error.getField(), error.getDefaultMessage())));
        ex.getBindingResult().getGlobalErrors().forEach(error -> errores.add(campo(
            error.getObjectName(), error.getDefaultMessage())));

        ProblemDetail problema = problema(HttpStatus.BAD_REQUEST, "datos_invalidos",
            "Datos inválidos", "Revisa los campos marcados e inténtalo de nuevo.", request);
        problema.setProperty("errors", errores);
        return respuesta(problema);
    }

    /** Violaciones de restricciones sobre parámetros o servicios ({@code @Validated}). */
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ProblemDetail> validacionDeParametros(ConstraintViolationException ex,
                                                                HttpServletRequest request) {
        List<Map<String, String>> errores = ex.getConstraintViolations().stream()
            .map(violacion -> campo(violacion.getPropertyPath().toString(), violacion.getMessage()))
            .toList();
        ProblemDetail problema = problema(HttpStatus.BAD_REQUEST, "datos_invalidos",
            "Datos inválidos", "Revisa los parámetros de la petición.", request);
        problema.setProperty("errors", errores);
        return respuesta(problema);
    }

    /** Un parámetro de ruta o de consulta no se puede convertir al tipo esperado. */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ProblemDetail> parametroInvalido(MethodArgumentTypeMismatchException ex,
                                                           HttpServletRequest request) {
        return respuesta(HttpStatus.BAD_REQUEST, "datos_invalidos", "Datos inválidos",
            "El parámetro '" + ex.getName() + "' no tiene un valor válido.", request);
    }

    /** Falta un parámetro obligatorio de la petición. */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ProblemDetail> parametroFaltante(MissingServletRequestParameterException ex,
                                                           HttpServletRequest request) {
        return respuesta(HttpStatus.BAD_REQUEST, "datos_invalidos", "Datos inválidos",
            "Falta el parámetro obligatorio '" + ex.getParameterName() + "'.", request);
    }

    /** El cuerpo no es JSON válido o no calza con el contrato. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemDetail> cuerpoIlegible(HttpMessageNotReadableException ex,
                                                        HttpServletRequest request) {
        return respuesta(HttpStatus.BAD_REQUEST, "datos_invalidos", "Datos inválidos",
            "El cuerpo de la petición no es un JSON válido para este recurso.", request);
    }

    /** Método HTTP no permitido sobre una ruta existente. */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ProblemDetail> metodoNoPermitido(HttpRequestMethodNotSupportedException ex,
                                                           HttpServletRequest request) {
        return respuesta(HttpStatus.METHOD_NOT_ALLOWED, "metodo_no_permitido",
            "Método no permitido", "Esa acción no está permitida en esta dirección.", request);
    }

    /** El cuerpo llega en un formato que la API no sabe leer (por ejemplo, texto plano). */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ProblemDetail> tipoDeContenidoNoSoportado(HttpMediaTypeNotSupportedException ex,
                                                                    HttpServletRequest request) {
        return respuesta(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "tipo_no_soportado",
            "Tipo de contenido no soportado",
            "El cuerpo de la petición debe enviarse como application/json.", request);
    }

    /** El cliente solo acepta formatos que la API no produce; el error sí viaja como ProblemDetail. */
    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    public ResponseEntity<ProblemDetail> formatoDeRespuestaNoAceptable(
            HttpMediaTypeNotAcceptableException ex, HttpServletRequest request) {
        return respuesta(HttpStatus.NOT_ACCEPTABLE, "tipo_no_aceptable",
            "Formato de respuesta no aceptable",
            "La API responde en application/json o application/problem+json.", request);
    }

    /**
     * Último recurso de la API: siempre responde JSON y nunca una página HTML. El detalle
     * técnico se registra en el log, pero no se envía al cliente.
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> errorNoControlado(Exception ex, HttpServletRequest request) {
        log.error("Error no controlado en la API {} {}", request.getMethod(), request.getRequestURI(), ex);
        return respuesta(HttpStatus.INTERNAL_SERVER_ERROR, "error_interno", "Error interno",
            "Ocurrió un problema inesperado. Vuelve a intentarlo; si persiste, avisa a quien administra el sistema.",
            request);
    }

    private static Map<String, String> campo(String campo, String mensaje) {
        Map<String, String> detalle = new LinkedHashMap<>();
        detalle.put("field", campo == null ? "" : campo);
        detalle.put("message", mensaje == null || mensaje.isBlank() ? "Valor inválido." : mensaje);
        return detalle;
    }

    private static ResponseEntity<ProblemDetail> respuesta(HttpStatus estado, String codigo, String titulo,
                                                           String detalle, HttpServletRequest request) {
        return respuesta(problema(estado, codigo, titulo, detalle, request));
    }

    private static ProblemDetail problema(HttpStatus estado, String codigo, String titulo,
                                          String detalle, HttpServletRequest request) {
        ProblemDetail problema = ProblemDetail.forStatusAndDetail(estado,
            detalle == null || detalle.isBlank() ? titulo : detalle);
        problema.setTitle(titulo);
        problema.setType(URI.create("urn:emporio:error:" + codigo));
        problema.setInstance(URI.create(request.getRequestURI()));
        problema.setProperty("error", codigo);
        return problema;
    }

    private static ResponseEntity<ProblemDetail> respuesta(ProblemDetail problema) {
        return ResponseEntity.status(problema.getStatus()).contentType(PROBLEM_JSON).body(problema);
    }

    /** Recurso inexistente: la API responde 404 y no un error interno. */
    public static class RecursoNoEncontradoException extends RuntimeException {
        public RecursoNoEncontradoException(String mensaje) {
            super(mensaje);
        }
    }

    /** Conflicto de estado detectado por la API. */
    public static class ConflictoException extends RuntimeException {
        public ConflictoException(String mensaje) {
            super(mensaje);
        }
    }
}

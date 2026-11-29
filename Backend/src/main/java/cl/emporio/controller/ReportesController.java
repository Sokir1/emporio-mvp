package cl.emporio.controller;

import cl.emporio.service.ReportesService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

/**
 * Pantalla y exportación del reporte ejecutivo.
 *
 * <p>Se monta bajo {@code /reportes/ejecutivo}: la regla {@code /reportes/**} de
 * {@code SecurityConfig} ya exige el rol {@code ADMIN}, así que la pantalla y el CSV
 * heredan esa protección sin tocar la configuración de seguridad.</p>
 */
@Controller
@RequestMapping("/reportes/ejecutivo")
public class ReportesController {

    private final ReportesService reportes;

    public ReportesController(ReportesService reportes) {
        this.reportes = reportes;
    }

    /** Reporte ejecutivo en HTML. Sin parámetros usa los últimos 30 días. */
    @GetMapping
    public String ejecutivo(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate desde,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate hasta,
            Model model) {
        ReportesService.ReporteEjecutivo reporte = reportes.generar(desde, hasta);
        model.addAttribute("reporte", reporte);
        model.addAttribute("title", "Reporte ejecutivo");
        return "reportes-ejecutivo";
    }

    /** Mismo reporte en CSV descargable, con celdas a prueba de fórmulas. */
    @GetMapping("/csv")
    public ResponseEntity<byte[]> csv(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate desde,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate hasta) {
        ReportesService.ReporteEjecutivo reporte = reportes.generar(desde, hasta);
        String contenido = "\uFEFF" + reportes.exportarCsv(reporte);
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=reporte-ejecutivo-" + reporte.hasta() + ".csv")
            .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
            .body(contenido.getBytes(StandardCharsets.UTF_8));
    }
}

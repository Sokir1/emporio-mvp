package cl.emporio.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

import java.io.IOException;
import java.util.Locale;

/** Respuestas JSON mínimas para clientes que no esperan HTML (por ejemplo, JavaScript). */
public final class RespuestaJson {

    private RespuestaJson() {}

    /** Determina si el cliente declara que acepta JSON. */
    public static boolean solicita(HttpServletRequest request) {
        if (request == null) return false;
        String acepta = request.getHeader(HttpHeaders.ACCEPT);
        return acepta != null && acepta.toLowerCase(Locale.ROOT).contains(MediaType.APPLICATION_JSON_VALUE);
    }

    public static void escribir(HttpServletResponse response, int estado, String codigo, String mensaje) throws IOException {
        response.setStatus(estado);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"error\":\"" + escapar(codigo) + "\",\"message\":\"" + escapar(mensaje) + "\"}");
        response.getWriter().flush();
    }

    private static String escapar(String valor) {
        if (valor == null) return "";
        StringBuilder salida = new StringBuilder(valor.length() + 8);
        for (char c : valor.toCharArray()) {
            switch (c) {
                case '"' -> salida.append("\\\"");
                case '\\' -> salida.append("\\\\");
                case '\n' -> salida.append("\\n");
                case '\r' -> salida.append("\\r");
                case '\t' -> salida.append("\\t");
                default -> {
                    if (c < 0x20) salida.append(String.format("\\u%04x", (int) c));
                    else salida.append(c);
                }
            }
        }
        return salida.toString();
    }
}

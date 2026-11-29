package cl.emporio.security;

import jakarta.servlet.http.HttpServletRequest;

/** Obtiene la IP de origen para auditoría y para el limitador de intentos. */
public final class DireccionCliente {

    private static final int MAX = 64;

    private DireccionCliente() {}

    /**
     * Devuelve la IP directa de la conexión. Deliberadamente no se confía en
     * {@code X-Forwarded-For}: cualquiera puede falsificarlo si la aplicación se publica
     * directamente. Detrás de un proxy inverso hay que configurar
     * {@code server.forward-headers-strategy=framework} para que {@code getRemoteAddr()}
     * refleje la IP real (ver docs/SEGURIDAD.md).
     */
    public static String obtener(HttpServletRequest request) {
        if (request == null) return "desconocida";
        String ip = request.getRemoteAddr();
        if (ip == null || ip.isBlank()) return "desconocida";
        ip = ip.replaceAll("[^0-9A-Fa-f:.]", "");
        if (ip.isBlank()) return "desconocida";
        return ip.length() > MAX ? ip.substring(0, MAX) : ip;
    }
}

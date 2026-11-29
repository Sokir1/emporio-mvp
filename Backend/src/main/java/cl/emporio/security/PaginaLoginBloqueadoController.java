package cl.emporio.security;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Página informativa posterior a un bloqueo de login. El limitador redirige aquí con
 * post/redirect/get para que recargar no reenvíe el formulario fallido.
 */
@Controller
public class PaginaLoginBloqueadoController {

    @GetMapping("/login/bloqueado")
    public String bloqueado(@RequestParam(name = "minutos", defaultValue = "15") int minutos, Model model) {
        int acotados = Math.max(1, Math.min(60, minutos));
        model.addAttribute("titulo", "Acceso bloqueado temporalmente");
        model.addAttribute("mensaje", "Demasiados intentos fallidos. Por seguridad, el ingreso queda bloqueado unos "
            + acotados + " minutos. Espera un momento y vuelve a intentarlo.");
        model.addAttribute("detalle", "Si no fuiste tú, avisa a quien administra el negocio para revisar el acceso.");
        return "seguridad";
    }
}

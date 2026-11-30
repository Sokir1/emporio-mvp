package cl.emporio.config;

import cl.emporio.api.ApiAccessDeniedHandler;
import cl.emporio.api.ApiAuthenticationEntryPoint;
import cl.emporio.repository.UserRepository;
import cl.emporio.security.AccesoDenegadoHandler;
import cl.emporio.security.AuditoriaSeguridad;
import cl.emporio.security.AutenticacionExitosaHandler;
import cl.emporio.security.AutenticacionFallidaHandler;
import cl.emporio.security.IdentificadorPeticion;
import cl.emporio.security.LoginAttemptService;
import cl.emporio.security.LoginBloqueoFiltro;
import cl.emporio.security.PaginaSeguridad;
import cl.emporio.security.PuntoEntradaAutenticacion;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.ServletListenerRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpMethod;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.session.SessionRegistryImpl;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.header.writers.PermissionsPolicyHeaderWriter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.session.HttpSessionEventPublisher;
import org.springframework.util.StringUtils;

/**
 * Configuración de seguridad del Emporio.
 *
 * <p>Modelo: aplicación local/LAN con login por formulario y dos roles (ADMIN y VENTAS).
 * El detalle de amenazas, controles y pendientes vive en {@code docs/SEGURIDAD.md}.</p>
 */
@Configuration
@EnableWebSecurity
@EnableScheduling
public class SecurityConfig {

    /**
     * Política para las plantillas propias: sin CDNs, sin scripts ni estilos inline y sin
     * conexiones externas. {@code frame-ancestors 'self'} es coherente con SAMEORIGIN.
     */
    private static final String CSP = "default-src 'self'; script-src 'self'; style-src 'self'; "
        + "img-src 'self' data:; font-src 'self'; connect-src 'self'; object-src 'none'; "
        + "base-uri 'self'; form-action 'self'; frame-ancestors 'self'";

    /**
     * Swagger UI aplica estilos en línea al renderizar el documento; sin
     * {@code style-src 'unsafe-inline'} la página se ve sin formato. La relajación se limita a
     * las rutas de documentación mediante una cadena de seguridad propia: las pantallas del
     * Emporio conservan la CSP estricta de arriba.
     */
    private static final String CSP_SWAGGER = "default-src 'self'; script-src 'self'; "
        + "style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self'; "
        + "connect-src 'self'; object-src 'none'; base-uri 'self'; frame-ancestors 'self'";

    /** Rutas accesibles sin autenticación. Todo lo demás exige sesión. */
    private static final String[] PUBLICAS = {
        "/assets/**", "/login", "/login/bloqueado", "/error", "/favicon.ico"
    };

    @Value("${emporio.security.sesiones-maximas:1}")
    private int sesionesMaximas = 1;

    @Value("${emporio.security.permissions-policy:camera=(), microphone=(), geolocation=(), payment=(), usb=()}")
    private String permissionsPolicy;

    @Value("${emporio.security.hsts.habilitado:false}")
    private boolean hstsHabilitado;

    @Value("${emporio.security.hsts.incluir-subdominios:true}")
    private boolean hstsIncluirSubdominios;

    @Value("${emporio.security.hsts.max-edad-segundos:31536000}")
    private long hstsMaxEdadSegundos;

    @Bean
    PasswordEncoder passwords() {
        return new BCryptPasswordEncoder();
    }

    /**
     * Marca la cuenta como bloqueada cuando superó el límite de intentos.
     *
     * <p>La comprobación se hace al cargar el usuario y se expresa con
     * {@code accountLocked}, no lanzando una excepción: Spring Security lanza su propio
     * {@code LockedException} antes de validar la contraseña y el
     * {@link AutenticacionFallidaHandler} puede responder con un mensaje claro. Si se
     * lanzara desde aquí, quedaría envuelta en {@code InternalAuthenticationServiceException}
     * y el filtro la registraría como error interno en cada intento.</p>
     *
     * <p>El bloqueo se consulta por usuario: cuando hay pares bloqueados de al menos tres
     * IPs distintas la cuenta queda bloqueada para cualquier IP; el detalle de intentos
     * se sigue guardando por usuario + IP.</p>
     */
    @Bean
    UserDetailsService users(UserRepository repository, LoginAttemptService intentos) {
        return name -> repository.findByUsernameIgnoreCase(name)
            .map(u -> User.withUsername(u.username)
                .password(u.passwordHash)
                .roles(u.role)
                .disabled(!u.enabled)
                .accountLocked(intentos.estaBloqueadoUsuario(u.username))
                .build())
            .orElseThrow(() -> new UsernameNotFoundException("Usuario no encontrado"));
    }

    /** Registro de sesiones usado por el control de sesiones concurrentes. */
    @Bean
    SessionRegistry sessionRegistry() {
        return new SessionRegistryImpl();
    }

    /** Notifica a la aplicación cuando una sesión se destruye para limpiar el registro. */
    @Bean
    ServletListenerRegistrationBean<HttpSessionEventPublisher> publicadorSesiones() {
        return new ServletListenerRegistrationBean<>(new HttpSessionEventPublisher());
    }

    /**
     * Cadena exclusiva de la documentación OpenAPI y Swagger UI.
     *
     * <p>Se evalúa antes que la cadena general y solo aplica a estas rutas. Exige una sesión
     * autenticada (como el resto de la aplicación), desactiva CSRF porque únicamente sirve
     * recursos GET y usa una CSP que permite los estilos en línea de Swagger UI sin relajar
     * la de las pantallas del Emporio.</p>
     */
    @Bean
    @Order(1)
    SecurityFilterChain openApiSecurity(HttpSecurity http) throws Exception {
        return http
            .securityMatcher("/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs", "/v3/api-docs/**")
            .authorizeHttpRequests(a -> a.anyRequest().authenticated())
            .csrf(c -> c.disable())
            .headers(h -> {
                h.contentSecurityPolicy(c -> c.policyDirectives(CSP_SWAGGER));
                h.frameOptions(f -> f.sameOrigin());
                h.referrerPolicy(r -> r.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER));
            })
            .exceptionHandling(e -> e.authenticationEntryPoint(new PuntoEntradaAutenticacion()))
            .build();
    }

    @Bean
    SecurityFilterChain security(HttpSecurity http, LoginAttemptService intentos, AuditoriaSeguridad auditoria,
                                 IdentificadorPeticion identificador, PaginaSeguridad pagina,
                                 SessionRegistry sesiones, Environment entorno) throws Exception {
        boolean hstsActivo = hstsHabilitado || entorno.acceptsProfiles(Profiles.of("prod"));

        PuntoEntradaAutenticacion entradaNavegador = new PuntoEntradaAutenticacion();
        AccesoDenegadoHandler denegadoNavegador = new AccesoDenegadoHandler(auditoria, identificador, pagina);
        ApiAuthenticationEntryPoint entradaApi = new ApiAuthenticationEntryPoint();
        ApiAccessDeniedHandler denegadoApi = new ApiAccessDeniedHandler(auditoria, identificador);

        CookieCsrfTokenRepository csrf = CookieCsrfTokenRepository.withHttpOnlyFalse();
        // La cookie del token no es HttpOnly (la necesita el JS), pero sí SameSite=Lax:
        // no viaja en peticiones cross-site que el navegador no considera de primer nivel.
        csrf.setCookieCustomizer(cookie -> cookie.sameSite("Lax"));
        CsrfTokenRequestAttributeHandler csrfHandler = new CsrfTokenRequestAttributeHandler();
        csrfHandler.setCsrfRequestAttributeName("_csrf");

        return http
            .authorizeHttpRequests(a -> a
                .requestMatchers(PUBLICAS).permitAll()
                // Reportes y exportaciones: solo ADMIN. La regla cubre explícitamente
                // /reportes/inventario.csv y cualquier reporte que se agregue después,
                // con cualquier método, para que no vuelva a quedar abierto por descuido.
                .requestMatchers("/reportes/**").hasRole("ADMIN")
                // Rutas administrativas explícitas, antes de las reglas generales.
                // El orden importa: lo más específico (/productos/nuevo) va antes que
                // cualquier regla de prefijo y antes del comodín final.
                .requestMatchers(HttpMethod.GET, "/productos/nuevo", "/productos/*/editar",
                    "/entradas/nueva", "/ubicaciones/**", "/proveedores/**", "/usuarios/**").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/productos/**", "/entradas/**", "/ubicaciones/**",
                    "/proveedores/**", "/usuarios/**", "/bodega/**", "/ventas/*/anular").hasRole("ADMIN")
                // API REST versionada: solo la auditoría de conciliación queda reservada a
                // ADMIN; la lectura y la creación de ventas son el uso autenticado normal.
                // La documentación (/v3/api-docs, /swagger-ui/**) tiene su propia cadena.
                .requestMatchers("/api/v1/reconciliation").hasRole("ADMIN")
                .requestMatchers("/api/v1/**").authenticated()
                // Todo lo demás (resumen, productos, bodega, ventas, alertas, movimientos,
                // mi cuenta) exige una sesión autenticada: es el uso diario de VENTAS.
                .anyRequest().authenticated())
            .formLogin(f -> f
                .loginPage("/login")
                .permitAll()
                .successHandler(new AutenticacionExitosaHandler(intentos, auditoria, identificador))
                .failureHandler(new AutenticacionFallidaHandler(intentos, auditoria, identificador)))
            .logout(l -> l
                .logoutUrl("/logout")
                .logoutSuccessUrl("/login?logout")
                .invalidateHttpSession(true)
                .clearAuthentication(true)
                .deleteCookies("JSESSIONID", "XSRF-TOKEN")
                .addLogoutHandler((request, response, authentication) -> auditoria.logout(
                    authentication == null ? "anónimo" : authentication.getName(),
                    cl.emporio.security.DireccionCliente.obtener(request),
                    identificador.obtener(request))))
            // No se usa remember-me; se declara deshabilitado para que quede explícito.
            .rememberMe(r -> r.disable())
            .sessionManagement(s -> s
                .sessionFixation(f -> f.changeSessionId())
                .sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED)
                .maximumSessions(sesionesMaximas)
                .maxSessionsPreventsLogin(false)
                .expiredUrl("/login?expired")
                .sessionRegistry(sesiones))
            .headers(h -> {
                h.contentSecurityPolicy(c -> c.policyDirectives(CSP));
                h.frameOptions(f -> f.sameOrigin());
                h.referrerPolicy(r -> r.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER));
                if (StringUtils.hasText(permissionsPolicy)) {
                    // Se registra el writer directamente: la DSL permissionsPolicy() está
                    // marcada para retiro en Spring Security 6.5.
                    h.addHeaderWriter(new PermissionsPolicyHeaderWriter(permissionsPolicy));
                }
                // Solo en producción (perfil prod o property explícita): HSTS sobre HTTP
                // local no aporta y confundiría al escritorio. Fuera de producción se
                // desactiva el writer por defecto para no anunciar HSTS por accidente.
                if (hstsActivo) {
                    h.httpStrictTransportSecurity(hsts -> hsts
                        .includeSubDomains(hstsIncluirSubdominios)
                        .maxAgeInSeconds(hstsMaxEdadSegundos));
                } else {
                    h.httpStrictTransportSecurity(hsts -> hsts.disable());
                }
            })
            // Token en cookie legible por JavaScript (XSRF-TOKEN) y en el atributo _csrf
            // que una plantilla puede publicar como <meta name="_csrf" content="...">.
            // El handler plano entrega el token sin enmascarar para que el JS lo reenvíe
            // tal cual en la cabecera X-XSRF-TOKEN; ver docs/SEGURIDAD.md.
            .csrf(c -> c.csrfTokenRepository(csrf).csrfTokenRequestHandler(csrfHandler))
            // Un par usuario/IP bloqueado se corta antes de validar credenciales: no
            // vuelve a contar el intento y queda auditado como LOGIN_BLOQUEADO.
            .addFilterBefore(new LoginBloqueoFiltro(intentos, auditoria, identificador),
                UsernamePasswordAuthenticationFilter.class)
            .exceptionHandling(e -> e
                // Los clientes de /api/v1 siempre reciben JSON 401/403; el navegador
                // conserva la redirección al login y la página de acceso denegado.
                .authenticationEntryPoint((request, response, exception) -> {
                    if (ApiAuthenticationEntryPoint.esRutaApi(request)) {
                        entradaApi.commence(request, response, exception);
                    } else {
                        entradaNavegador.commence(request, response, exception);
                    }
                })
                .accessDeniedHandler((request, response, exception) -> {
                    if (ApiAuthenticationEntryPoint.esRutaApi(request)) {
                        denegadoApi.handle(request, response, exception);
                    } else {
                        denegadoNavegador.handle(request, response, exception);
                    }
                }))
            .build();
    }
}

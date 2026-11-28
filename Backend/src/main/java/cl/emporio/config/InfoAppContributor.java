package cl.emporio.config;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.info.Info;
import org.springframework.boot.actuate.info.InfoContributor;
import org.springframework.boot.info.BuildProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Publica {@code info.app.*} en {@code /actuator/info}.
 *
 * <p>La versión sale de {@code META-INF/build-info.properties} (lo genera
 * {@code spring-boot-maven-plugin:build-info}). Si el jar se compiló sin ese
 * archivo, se usa el fallback de {@code application.properties}. Nombre y
 * descripción también admiten override por property.</p>
 *
 * <p>Se apaga {@code management.info.env.enabled} para que el contributor de
 * entorno no pise este {@code app} con los placeholders sin resolver.</p>
 */
@Component
public class InfoAppContributor implements InfoContributor {

    private final ObjectProvider<BuildProperties> buildInfo;
    private final String nombre;
    private final String descripcion;
    private final String versionFallback;

    public InfoAppContributor(
            ObjectProvider<BuildProperties> buildInfo,
            @Value("${info.app.name:emporio}") String nombre,
            @Value("${info.app.description:Sistema de ventas, inventario y bodega del Emporio}") String descripcion,
            @Value("${info.app.version:1.0.0}") String versionFallback) {
        this.buildInfo = buildInfo;
        this.nombre = nombre;
        this.descripcion = descripcion;
        this.versionFallback = versionFallback;
    }

    @Override
    public void contribute(Info.Builder builder) {
        BuildProperties build = buildInfo.getIfAvailable();
        Map<String, Object> app = new LinkedHashMap<>();
        app.put("name", nombre);
        app.put("version", build != null ? build.getVersion() : versionFallback);
        app.put("description", descripcion);
        builder.withDetail("app", app);
    }
}

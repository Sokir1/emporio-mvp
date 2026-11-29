package cl.emporio;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Reglas de arquitectura ejecutables. Protegen la dirección de dependencias que
 * describe {@code docs/ARCHITECTURE.md}: las capas de entrada (controller/web y
 * la API REST) conocen al servicio, pero el servicio, el modelo y los
 * repositorios nunca dependen de ellas.
 */
@AnalyzeClasses(packages = "cl.emporio", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureRulesTest {

    @ArchTest
    static final ArchRule servicio_no_depende_de_capas_de_entrada = noClasses()
        .that().resideInAPackage("..service..")
        .should().dependOnClassesThat()
        .resideInAnyPackage("cl.emporio.controller..", "cl.emporio.web..", "cl.emporio.api..")
        .because("InventoryService y sus comandos deben poder reutilizarse fuera de la web y de la API");

    @ArchTest
    static final ArchRule modelo_no_depende_de_capas_externas = noClasses()
        .that().resideInAPackage("..model..")
        .should().dependOnClassesThat()
        .resideInAnyPackage("cl.emporio.controller..", "cl.emporio.web..", "cl.emporio.service..",
            "cl.emporio.repository..", "cl.emporio.api..")
        .because("las entidades JPA son dominio puro y no conocen la aplicación");

    @ArchTest
    static final ArchRule repositorio_no_depende_de_capas_de_entrada = noClasses()
        .that().resideInAPackage("..repository..")
        .should().dependOnClassesThat()
        .resideInAnyPackage("cl.emporio.controller..", "cl.emporio.service..", "cl.emporio.api..")
        .because("los repositorios solo exponen consultas Spring Data sobre el modelo");

    @ArchTest
    static final ArchRule api_no_depende_de_controller_ni_web = noClasses()
        .that().resideInAPackage("..api..")
        .should().dependOnClassesThat()
        .resideInAnyPackage("cl.emporio.controller..", "cl.emporio.web..")
        .because("la API REST es una fachada JSON sobre los servicios y no reutiliza los formularios MVC");
}

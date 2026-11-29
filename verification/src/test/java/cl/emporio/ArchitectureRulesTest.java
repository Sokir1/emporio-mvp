package cl.emporio;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Reglas de arquitectura ejecutables. Protegen la dirección de dependencias que
 * describe {@code docs/ARCHITECTURE.md}: las capas de entrada (controller/web)
 * conocen al servicio, pero el servicio, el modelo y los repositorios nunca
 * dependen de ellas.
 */
@AnalyzeClasses(packages = "cl.emporio", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureRulesTest {

    @ArchTest
    static final ArchRule servicio_no_depende_de_controller_ni_web = noClasses()
        .that().resideInAPackage("..service..")
        .should().dependOnClassesThat().resideInAnyPackage("..controller..", "..web..")
        .because("InventoryService y sus comandos deben poder reutilizarse fuera de la web");

    @ArchTest
    static final ArchRule modelo_no_depende_de_capas_externas = noClasses()
        .that().resideInAPackage("..model..")
        .should().dependOnClassesThat()
        .resideInAnyPackage("..controller..", "..web..", "..service..", "..repository..")
        .because("las entidades JPA son dominio puro y no conocen la aplicación");

    @ArchTest
    static final ArchRule repositorio_no_depende_de_controller_ni_service = noClasses()
        .that().resideInAPackage("..repository..")
        .should().dependOnClassesThat().resideInAnyPackage("..controller..", "..service..")
        .because("los repositorios solo exponen consultas Spring Data sobre el modelo");
}

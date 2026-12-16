package com.enterprise.openfinance.consentauthorization.architecture;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.web.bind.annotation.RestController;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * ADR-028 layer rules for svc-of-consent-authorization. The internal JWT lifecycle
 * slice lives in the same layers (domain.jwtlifecycle, application.jwtlifecycle,
 * infrastructure.jwtlifecycle). Runs under ./gradlew check.
 */
class HexagonalArchitectureTest {

    private static final String ROOT = "com.enterprise.openfinance.consentauthorization";
    private static final String[] DOMAIN = {ROOT + ".domain.."};
    private static final String[] APPLICATION = {ROOT + ".application.."};
    private static final String[] INFRASTRUCTURE = {ROOT + ".infrastructure.."};

    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages(ROOT);

    @Test
    void domainDependsOnNoOtherLayerAndNoFramework() {
        noClasses().that().resideInAnyPackage(DOMAIN)
                .should().dependOnClassesThat().resideInAnyPackage(concat(APPLICATION, INFRASTRUCTURE,
                        "org.springframework..", "jakarta.persistence..", "org.apache.kafka..",
                        "org.springframework.kafka..", "com.mongodb..", "org.springframework.data..",
                        "com.fasterxml..", "org.hibernate.."))
                .check(CLASSES);
    }

    @Test
    void applicationDependsOnNoInfrastructure() {
        noClasses().that().resideInAnyPackage(APPLICATION)
                .should().dependOnClassesThat().resideInAnyPackage(INFRASTRUCTURE)
                .check(CLASSES);
    }

    /** HTTP is an adapter concern: no Spring Web types (UriComponentsBuilder, ResponseEntity, ...) inside the hexagon. */
    @Test
    void applicationAndDomainDoNotDependOnSpringWeb() {
        noClasses().that().resideInAnyPackage(concat(DOMAIN, APPLICATION))
                .should().dependOnClassesThat().resideInAnyPackage("org.springframework.web..")
                .check(CLASSES);
    }

    @Test
    void controllersAndListenersUseInboundPortsNotApplicationServices() {
        noClasses().that().areAnnotatedWith(RestController.class)
                .or().containAnyMethodsThat(DescribedPredicate.describe("are @KafkaListener methods",
                        method -> method.isAnnotatedWith(KafkaListener.class)))
                .should().dependOnClassesThat().resideInAnyPackage(APPLICATION)
                .check(CLASSES);
    }

    @Test
    void outboundPortImplementationsLiveInInfrastructure() {
        classes().that().implement(resideInAPackage("..domain.port.out.."))
                .should().resideInAnyPackage(INFRASTRUCTURE)
                .check(CLASSES);
    }

    /**
     * Pinned package root (cicd-templates rule 5): the layers sit directly under
     * ROOT, so the only domain package is ROOT.domain (sub-packages such as
     * domain.jwtlifecycle are allowed beneath it), and likewise for application
     * and infrastructure.
     */
    @Test
    void theOnlyLayerPackagesAreThoseDirectlyUnderTheRoot() {
        noClasses().that().resideInAPackage("..domain..")
                .should().resideOutsideOfPackage(ROOT + ".domain..")
                .as("the only domain package is " + ROOT + ".domain..")
                .check(CLASSES);
        noClasses().that().resideInAPackage("..application..")
                .should().resideOutsideOfPackage(ROOT + ".application..")
                .as("the only application package is " + ROOT + ".application..")
                .check(CLASSES);
        noClasses().that().resideInAPackage("..infrastructure..")
                .should().resideOutsideOfPackage(ROOT + ".infrastructure..")
                .as("the only infrastructure package is " + ROOT + ".infrastructure..")
                .check(CLASSES);
    }

    private static String[] concat(String[] first, String[] second, String... rest) {
        String[] all = new String[first.length + second.length + rest.length];
        System.arraycopy(first, 0, all, 0, first.length);
        System.arraycopy(second, 0, all, first.length, second.length);
        System.arraycopy(rest, 0, all, first.length + second.length, rest.length);
        return all;
    }
}

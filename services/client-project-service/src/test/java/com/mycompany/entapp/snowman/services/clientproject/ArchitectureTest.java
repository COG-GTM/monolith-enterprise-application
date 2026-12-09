package com.mycompany.entapp.snowman.services.clientproject;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideOutsideOfPackages;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

@AnalyzeClasses(packagesOf = ClientProjectApplication.class, importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {
    private static final String SNOWMAN = "com.mycompany.entapp.snowman..";
    private static final String LOCAL = ClientProjectApplication.class.getPackageName();
    private static final String COMMONS = "com.mycompany.entapp.snowman.services.commons..";

    @ArchTest
    static final ArchRule noCrossContextDependencies = noClasses()
            .should().dependOnClassesThat(resideInAPackage(SNOWMAN)
                    .and(resideOutsideOfPackages(LOCAL + "..", COMMONS)));

    @ArchTest
    static final ArchRule domainDoesNotDependOnOuterLayers = noClasses()
            .that().resideInAPackage(LOCAL + ".domain..")
            .should().dependOnClassesThat().resideInAnyPackage(
                    LOCAL, LOCAL + ".application..", LOCAL + ".adapter..", COMMONS, "org.springframework..")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule applicationDoesNotDependOnAdapters = noClasses()
            .that().resideInAPackage(LOCAL + ".application..")
            .should().dependOnClassesThat().resideInAnyPackage(LOCAL, LOCAL + ".adapter..")
            .allowEmptyShould(true);
}

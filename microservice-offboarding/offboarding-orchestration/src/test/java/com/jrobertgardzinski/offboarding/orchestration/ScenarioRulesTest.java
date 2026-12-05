package com.jrobertgardzinski.offboarding.orchestration;

import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.orchestration.Orchestration;
import com.jrobertgardzinski.orchestration.transaction.Transactions;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * The promises of the orchestration layer that the compiler cannot hold, as security's
 * ScenarioRulesTest states them (the shared workspace todo.md, section 7).
 */
class ScenarioRulesTest {

    private static final JavaClasses SCENARIOS = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.jrobertgardzinski.offboarding.orchestration");

    @Test
    @DisplayName("the layer holds scenarios only: a port or a step a scenario calls lives in offboarding-usecase")
    void the_layer_holds_scenarios_only() {
        classes()
                .that().areTopLevelClasses()
                .should().beAssignableTo(Orchestration.class)
                .check(SCENARIOS);
    }

    @Test
    @DisplayName("an AllOrNothing never sees the transaction engine, so it cannot step outside the runner's transaction")
    void all_or_nothing_does_not_see_the_engine() {
        noClasses()
                .that().areAssignableTo(AllOrNothing.class)
                .should().dependOnClassesThat().areAssignableTo(Transactions.class)
                .check(SCENARIOS);
    }

    @Test
    @DisplayName("a scenario never runs another: kinds would mix, scenarios are joined by events")
    void a_scenario_does_not_run_another() {
        noClasses()
                .that().areAssignableTo(Orchestration.class)
                .should().dependOnClassesThat(anotherScenario())
                .check(SCENARIOS);
    }

    /** A scenario of this service: not the library's own kinds. */
    private static DescribedPredicate<JavaClass> anotherScenario() {
        return new DescribedPredicate<>("another scenario of this service") {
            @Override
            public boolean test(JavaClass target) {
                return target.isAssignableTo(Orchestration.class)
                        && !target.getPackageName().equals(Orchestration.class.getPackageName());
            }
        };
    }
}

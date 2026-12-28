package com.jrobertgardzinski.portal.lab.playground.deletion;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions.InjectedFailure;
import com.jrobertgardzinski.portal.lab.playground.deletion.portal.Architecture;
import com.jrobertgardzinski.portal.lab.playground.deletion.portal.Content;
import com.jrobertgardzinski.portal.lab.playground.deletion.portal.Portal;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Combinators;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.Parameter;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Anna deletes her account, in every architecture and after posting every combination of content.
 * What differs between the architectures is in {@link Portal}.
 */
@ParameterizedClass(name = "{0}, posted {1}")
@MethodSource("everyArchitectureWithEveryContent")
class AccountDeletionTest {

    static final Email ANNA = Email.of("anna@example.com");
    static final Set<Content> NOTHING = Set.of();

    @Parameter(0)
    Architecture architecture;
    @Parameter(1)
    Set<Content> posted;

    Portal portal;
    UserId anna;

    // tag::given[]
    @BeforeEach
    void anna_has_an_account_and_posted() {
        portal = new Portal(architecture);
        anna = portal.accounts.register(ANNA);
        portal.post(anna, posted);
    }
    // end::given[]

    // ---------- the story ----------

    // tag::failed[]
    @Test
    void failed_account_deletion() {
        portal.accounts.breakDeletion();
        anna_deletes_her_account_in_vain();
        portal.deliverEvents();

        assertTrue(portal.accounts.exists(ANNA));
        assertEquals(switch (architecture) {
            // one transaction: the rollback brought it all back
            case MONOLITH -> posted;
            // only they had their own transaction
            case MONOLITH_WITH_SEPARATE_COMMENTS -> postedWithoutComments();
            // a transaction per process: the content is lost
            case MICROSERVICES -> NOTHING;
            // the content was only hidden, and is restored
            case MONOLITH_WITH_SEPARATE_ACCOUNTS_AND_SAGA, MICROSERVICES_WITH_SAGA -> posted;
        }, portal.visibleContentOf(anna));
    }
    // end::failed[]

    // tag::successful[]
    @Test
    void successful_account_deletion() {
        portal.deleteAccount(ANNA);
        portal.deliverEvents();

        assertFalse(portal.accounts.exists(ANNA));
        assertEquals(NOTHING, portal.visibleContentOf(anna));
        assertEquals(NOTHING, portal.hiddenContentOf(anna));
    }
    // end::successful[]

    // tag::in-vain[]
    private void anna_deletes_her_account_in_vain() {
        switch (architecture) {
            case MONOLITH, MONOLITH_WITH_SEPARATE_COMMENTS, MICROSERVICES ->
                    assertThrows(InjectedFailure.class, () -> portal.deleteAccount(ANNA));
            // she only asks; the failure comes later, and the saga handles it
            case MONOLITH_WITH_SEPARATE_ACCOUNTS_AND_SAGA, MICROSERVICES_WITH_SAGA -> portal.deleteAccount(ANNA);
        }
    }
    // end::in-vain[]

    private Set<Content> postedWithoutComments() {
        return posted.stream().filter(content -> content != Content.COMMENT).collect(Collectors.toSet());
    }

    // tag::every-content[]
    static Stream<Arguments> everyArchitectureWithEveryContent() {
        return Combinators.combine(Arbitraries.of(Architecture.class), Arbitraries.of(Content.class).set())
                .as(Arguments::of)
                .allValues().orElseThrow();
    }
    // end::every-content[]
}

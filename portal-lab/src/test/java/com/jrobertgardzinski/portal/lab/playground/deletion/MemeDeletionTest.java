package com.jrobertgardzinski.portal.lab.playground.deletion;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions.InjectedFailure;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.content.Comment;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.content.Meme;
import com.jrobertgardzinski.portal.lab.playground.deletion.portal.Architecture;
import com.jrobertgardzinski.portal.lab.playground.deletion.portal.Portal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.Parameter;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.EnumSet;
import java.util.Set;

import static com.jrobertgardzinski.portal.lab.playground.deletion.MemeDeletionTest.Trace.BOBS_COMMENT;
import static com.jrobertgardzinski.portal.lab.playground.deletion.MemeDeletionTest.Trace.MEME;
import static com.jrobertgardzinski.portal.lab.playground.deletion.MemeDeletionTest.Trace.SAVED_COMMENT;
import static com.jrobertgardzinski.portal.lab.playground.deletion.MemeDeletionTest.Trace.SAVED_MEME;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Anna deletes her meme, in every architecture. Bob commented on it and saved both the meme and his
 * comment, so the deletion reaches three BCs. What differs between the architectures is in {@link Portal}.
 */
@ParameterizedClass
@EnumSource
class MemeDeletionTest {

    /** What exists because of the meme. */
    enum Trace { MEME, BOBS_COMMENT, SAVED_MEME, SAVED_COMMENT }

    static final Set<Trace> EVERYTHING = EnumSet.allOf(Trace.class);
    static final Set<Trace> NOTHING = Set.of();

    @Parameter
    Architecture architecture;

    Portal portal;
    UserId anna;
    UserId bob;
    Meme meme;
    Comment comment;

    // tag::given[]
    @BeforeEach
    void anna_posted_a_meme_and_bob_commented_and_saved() {
        portal = new Portal(architecture);
        anna = portal.accounts.register(Email.of("anna@example.com"));
        bob = portal.accounts.register(Email.of("bob@example.com"));
        meme = portal.memes.publish(anna);
        comment = portal.comments.write(meme, bob);
        portal.savedItems.save(meme, bob);
        portal.savedItems.save(comment, bob);
    }
    // end::given[]

    // tag::failed[]
    @Test
    void failed_meme_deletion() {
        portal.memes.process.database.failBeforeCommit();
        assertThrows(InjectedFailure.class, () -> portal.memes.deleteMeme(meme, anna));
        portal.deliverEvents();

        assertEquals(switch (architecture) {
            // one transaction: the rollback brought it all back
            case MONOLITH, MONOLITH_WITH_SEPARATE_ACCOUNTS_AND_SAGA -> EVERYTHING;
            // Bob saved a comment that is no longer there
            case MONOLITH_WITH_SEPARATE_COMMENTS ->
                    Set.of(MEME, SAVED_MEME, SAVED_COMMENT);
            // a transaction per process: only the meme came back
            case MICROSERVICES -> Set.of(MEME);
            // no commit, so no event: nobody else heard of it
            case MICROSERVICES_WITH_SAGA -> EVERYTHING;
        }, whatIsLeft());
    }
    // end::failed[]

    // tag::successful[]
    @Test
    void successful_meme_deletion() {
        portal.memes.deleteMeme(meme, anna);

        assertEquals(switch (architecture) {
            // everything went before Anna got her answer
            case MONOLITH, MONOLITH_WITH_SEPARATE_COMMENTS, MONOLITH_WITH_SEPARATE_ACCOUNTS_AND_SAGA,
                 MICROSERVICES -> NOTHING;
            // only the meme went: the others have not heard of it yet
            case MICROSERVICES_WITH_SAGA -> Set.of(BOBS_COMMENT, SAVED_MEME, SAVED_COMMENT);
        }, whatIsLeft());

        portal.deliverEvents();
        assertEquals(NOTHING, whatIsLeft());
    }
    // end::successful[]

    // tag::comments-failing[]
    @Test
    void meme_deletion_while_comments_are_failing() {
        portal.comments.process.database.failBeforeCommit(); // in the monolith this is everybody's transaction

        switch (architecture) {
            case MONOLITH, MONOLITH_WITH_SEPARATE_COMMENTS, MONOLITH_WITH_SEPARATE_ACCOUNTS_AND_SAGA -> {
                assertThrows(InjectedFailure.class, () -> portal.memes.deleteMeme(meme, anna));
                assertEquals(EVERYTHING, whatIsLeft());
            }
            // the meme and the comment come back, but Bob's saved items had already committed
            case MICROSERVICES -> {
                assertThrows(InjectedFailure.class, () -> portal.memes.deleteMeme(meme, anna));
                assertEquals(Set.of(MEME, BOBS_COMMENT), whatIsLeft());
            }
            // Anna's meme goes at once; the event waits until the comments can take it
            case MICROSERVICES_WITH_SAGA -> {
                portal.memes.deleteMeme(meme, anna);
                assertThrows(InjectedFailure.class, portal::deliverEvents);
                assertEquals(Set.of(BOBS_COMMENT, SAVED_COMMENT), whatIsLeft());

                portal.deliverEvents(); // delivered again, and this time the comments work
                assertEquals(NOTHING, whatIsLeft());
            }
        }
    }
    // end::comments-failing[]

    private Set<Trace> whatIsLeft() {
        Set<Trace> left = EnumSet.noneOf(Trace.class);
        if (portal.memes.has(meme)) left.add(MEME);
        if (portal.comments.has(comment)) left.add(BOBS_COMMENT);
        if (portal.savedItems.has(meme, bob)) left.add(SAVED_MEME);
        if (portal.savedItems.has(comment, bob)) left.add(SAVED_COMMENT);
        return left;
    }
}

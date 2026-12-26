package com.jrobertgardzinski.portal.lab.playground.deletion;

import com.jrobertgardzinski.email.domain.Email;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.content.Comment;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.content.Meme;
import com.jrobertgardzinski.portal.lab.playground.deletion.portal.Architecture;
import com.jrobertgardzinski.portal.lab.playground.deletion.portal.Portal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.Parameter;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Anna deletes her comment, which Bob saved. When it goes together with her account, Bob's list
 * is cleaned. When she deletes just the comment, nobody is told, as microservice-comments' README
 * says, so in every architecture his list points at nothing.
 */
@ParameterizedClass
@EnumSource
class CommentDeletionTest {

    static final Email ANNA = Email.of("anna@example.com");

    @Parameter
    Architecture architecture;

    Portal portal;
    UserId anna;
    UserId bob;
    Meme meme;
    Comment comment;

    // tag::given[]
    @BeforeEach
    void anna_commented_and_bob_saved_the_comment() {
        portal = new Portal(architecture);
        anna = portal.accounts.register(ANNA);
        bob = portal.accounts.register(Email.of("bob@example.com"));
        meme = portal.memes.publish(bob);
        comment = portal.comments.write(meme, anna);
        portal.savedItems.save(comment, bob);
    }
    // end::given[]

    // tag::comment[]
    @Test
    void comment_deletion_leaves_a_dead_reference() {
        portal.comments.deleteComment(comment, anna);
        portal.deliverEvents();

        assertFalse(portal.comments.has(comment));
        assertTrue(portal.savedItems.has(comment, bob)); // it points at nothing
    }
    // end::comment[]

    // tag::account[]
    @Test
    void account_deletion_leaves_no_dead_reference() {
        portal.deleteAccount(ANNA);
        portal.deliverEvents();

        assertFalse(portal.comments.has(comment));
        assertFalse(portal.savedItems.has(comment, bob));
    }
    // end::account[]
}

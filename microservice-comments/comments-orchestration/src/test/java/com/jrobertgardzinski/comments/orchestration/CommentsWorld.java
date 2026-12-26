package com.jrobertgardzinski.comments.orchestration;

import com.jrobertgardzinski.comments.domain.CommentEvents;
import com.jrobertgardzinski.comments.domain.FakeCommentRepository;
import com.jrobertgardzinski.comments.domain.FakeCommentVotes;
import com.jrobertgardzinski.comments.usecase.CommentModeration;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.database.InMemoryTable;
import com.jrobertgardzinski.orchestration.test.messaging.InMemoryBroker;
import com.jrobertgardzinski.orchestration.test.messaging.InMemoryOutbox;
import com.jrobertgardzinski.voting.VoteDirection;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * This service's database, in memory: every port a scenario writes through keeps its rows in a
 * table of ONE engine, so a rollback takes all of them back together — the world the
 * {@code AllOrNothing} contracts break on request. {@link #ALICE}'s comment {@value #COMMENT} hangs
 * under meme {@value #MEME}, with {@link #BOB}'s up-vote on it, before any test begins.
 */
final class CommentsWorld {

    static final String MEME = "m1";
    static final String COMMENT = "c1";
    static final UserId ALICE = UserId.random();
    static final UserId BOB = UserId.random();

    final FakeTransactions database = new FakeTransactions();
    final FakeCommentRepository comments = new FakeCommentRepository(database);
    final FakeCommentVotes votes = new FakeCommentVotes(database);
    private final InMemoryOutbox<String> outbox = new InMemoryOutbox<>(database, new InMemoryBroker<>());
    /** Each deleted comment leaves as its id, and only after the commit. */
    final CommentEvents events = (memeId, commentIds) -> commentIds.forEach(outbox::append);
    private final InMemoryTable<String, Boolean> hiddenRows = new InMemoryTable<>(database);

    final CommentModeration moderation = new CommentModeration() {
        @Override
        public void setHidden(String commentId, boolean hidden) {
            hiddenRows.put(commentId, hidden);
        }

        @Override
        public boolean isHidden(String commentId) {
            return hiddenRows.find(commentId).orElse(false);
        }

        @Override
        public Set<String> hiddenIn(String memeId) {
            return hiddenRows.snapshot().entrySet().stream()
                    .filter(Map.Entry::getValue)
                    .map(Map.Entry::getKey)
                    .filter(id -> comments.find(id).map(c -> c.memeId().equals(memeId)).orElse(false))
                    .collect(Collectors.toSet());
        }
    };

    CommentsWorld() {
        comments.wrote(COMMENT, MEME, ALICE);
        votes.cast(COMMENT, BOB.toString(), VoteDirection.UP);
    }

    /** Everything a scenario of this service can change, as values that compare. */
    Object state() {
        return List.of(
                comments.findByMeme(MEME),
                votes.scoreOf(COMMENT),
                votes.voteOf(COMMENT, ALICE.toString()),
                votes.voteOf(COMMENT, BOB.toString()),
                hiddenRows.snapshot(),
                outbox.sent());
    }
}

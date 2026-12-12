package com.jrobertgardzinski.portal.lab.world;

import com.jrobertgardzinski.comments.domain.FakeCommentRepository;
import com.jrobertgardzinski.comments.domain.FakeCommentVotes;
import com.jrobertgardzinski.comments.usecase.MarkUserCommentsForErasure;
import com.jrobertgardzinski.comments.usecase.PurgeUserComments;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.test.Broker;
import com.jrobertgardzinski.orchestration.test.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.InMemoryOutbox;
import com.jrobertgardzinski.purge.PurgeRule;
import com.jrobertgardzinski.voting.VoteDirection;

import java.time.Clock;
import java.util.List;
import java.util.Optional;

/**
 * Comments' share of a closure. Destroying announces what went under each meme, as the closure
 * participant does in production: the use case only returns it.
 */
public final class CommentsPart {

    private final FakeCommentRepository rows;
    private final FakeCommentVotes votes;
    private final InMemoryOutbox<Message> outbox;
    private final MarkUserCommentsForErasure hide;
    private final PurgeUserComments destroy;

    CommentsPart(FakeTransactions database, Clock clock, Broker<Message> broker) {
        this.rows = new FakeCommentRepository(database);
        this.votes = new FakeCommentVotes(database);
        this.outbox = new InMemoryOutbox<>(database, broker);
        this.hide = new MarkUserCommentsForErasure(rows, clock);
        this.destroy = new PurgeUserComments(rows, rows, votes, new PurgeRule.Delete());
    }

    public void hide(UserId leaver) {
        hide.execute(leaver);
    }

    public void destroy(UserId leaver) {
        PurgeUserComments.Purged purged = destroy.execute(leaver, Optional.of(new PurgeRule.Delete()));
        purged.deletedByMeme().forEach((memeId, commentIds) ->
                outbox.append(new Message.CommentsDeleted(memeId, List.copyOf(commentIds))));
    }

    void wrote(String commentId, String memeId, UserId author) {
        rows.wrote(commentId, memeId, author);
    }

    void upvoted(String commentId, UserId voter) {
        votes.cast(commentId, voter.toString(), VoteDirection.UP);
    }

    FakeCommentRepository rows() {
        return rows;
    }

    FakeCommentVotes votes() {
        return votes;
    }
}

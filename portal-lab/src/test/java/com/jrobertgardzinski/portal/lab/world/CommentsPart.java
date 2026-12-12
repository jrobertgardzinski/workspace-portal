package com.jrobertgardzinski.portal.lab.world;

import com.jrobertgardzinski.closure.ClosureConfirmations;
import com.jrobertgardzinski.comments.closure.CommentsClosureParticipant;
import com.jrobertgardzinski.comments.deletion.CommentsDeletionParticipant;
import com.jrobertgardzinski.comments.domain.CommentEvents;
import com.jrobertgardzinski.comments.domain.FakeCommentRepository;
import com.jrobertgardzinski.comments.domain.FakeCommentVotes;
import com.jrobertgardzinski.comments.usecase.DeleteThread;
import com.jrobertgardzinski.comments.usecase.MarkUserCommentsForErasure;
import com.jrobertgardzinski.comments.usecase.PurgeUserComments;
import com.jrobertgardzinski.comments.usecase.RestoreUserComments;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.observation.Observations;
import com.jrobertgardzinski.orchestration.test.Broker;
import com.jrobertgardzinski.orchestration.test.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.InMemoryOutbox;
import com.jrobertgardzinski.purge.PurgeRule;
import com.jrobertgardzinski.voting.VoteDirection;

import java.time.Clock;
import java.util.List;
import java.util.Optional;

/**
 * Comments' share of a closure, and its hop of a meme's cascade. The saga's participant and the
 * cascade's share the rows, the outbox and the transactions, as they share the service.
 * Destroying announces what went under each meme, as the participant does in production: the use
 * case only returns it.
 */
public final class CommentsPart {

    private final FakeTransactions database;
    private final FakeCommentRepository rows;
    private final FakeCommentVotes votes;
    private final InMemoryOutbox<Wire.Post> outbox;
    private final CommentEvents events;
    private final MarkUserCommentsForErasure hide;
    private final PurgeUserComments destroy;
    private final RestoreUserComments restore;

    CommentsPart(FakeTransactions database, Clock clock, Broker<Wire.Post> topics) {
        this.database = database;
        this.rows = new FakeCommentRepository(database);
        this.votes = new FakeCommentVotes(database);
        this.outbox = new InMemoryOutbox<>(database, topics);
        this.events = (memeId, commentIds) -> outbox.append(new Wire.Post(Wire.COMMENTS_EVENTS, memeId,
                new Message.CommentsDeleted(memeId, List.copyOf(commentIds))));
        this.hide = new MarkUserCommentsForErasure(rows, clock);
        this.destroy = new PurgeUserComments(rows, rows, votes, new PurgeRule.Delete());
        this.restore = new RestoreUserComments(rows);
    }

    public void hide(UserId leaver) {
        hide.execute(leaver);
    }

    public void destroy(UserId leaver) {
        destroy.execute(leaver, Optional.of(new PurgeRule.Delete())).deletedByMeme()
                .forEach(events::commentsDeleted);
    }

    /** Comments' side of the saga, as deployed; see {@link MemesPart#closureParticipant()}. */
    public CommentsClosureParticipant closureParticipant() {
        ClosureConfirmations confirmations = (sagaId, leaver, reserved) -> outbox.append(new Wire.Post(
                Wire.COMMENTS_EVENTS, sagaId, new Message.Confirmation(sagaId, leaver.toString(), reserved)));
        return new CommentsClosureParticipant(hide, restore, destroy, events, confirmations,
                Observations.silent(), database);
    }

    /** Comments' hop of a meme's cascade: the thread goes, and what went is announced. */
    CommentsDeletionParticipant deletionParticipant() {
        return new CommentsDeletionParticipant(new DeleteThread(rows, rows, votes), events, database);
    }

    void wrote(String commentId, String memeId, UserId author) {
        rows.wrote(commentId, memeId, author);
    }

    void upvoted(String commentId, UserId voter) {
        votes.cast(commentId, voter.toString(), VoteDirection.UP);
    }

    public FakeCommentRepository rows() {
        return rows;
    }

    FakeCommentVotes votes() {
        return votes;
    }
}

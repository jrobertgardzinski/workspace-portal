package com.jrobertgardzinski.comments.orchestration;

import com.jrobertgardzinski.comments.domain.Comment;
import com.jrobertgardzinski.comments.domain.CommentEvents;
import com.jrobertgardzinski.comments.domain.CommentRepository;
import com.jrobertgardzinski.comments.domain.CommentVotes;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.AllOrNothing;

import java.util.List;
import java.util.Optional;

/**
 * Remove one comment and its votes, subject to authority: the author may remove their own, a
 * moderator may remove anyone's. The boundary decides who is a moderator (from the roles
 * microservice-security reports); this scenario enforces the rule and does the teardown.
 *
 * <p>All or nothing: the comment's votes, the comment itself and the announcement that it is gone
 * go together, and the authority they went on is read in the same transaction. Whoever saved the
 * comment learns from the announcement that there is nothing left to point at.
 */
public final class DeleteComment extends AllOrNothing<DeleteComment.Input, DeleteComment.Result> {

    /** @param callerIsModerator a MODERATOR or an ADMIN, as the boundary read the caller's roles */
    public record Input(String memeId, String commentId, UserId caller, boolean callerIsModerator) {
    }

    public enum Status { DELETED, FORBIDDEN, NO_SUCH_COMMENT }

    /** {@code byModerator} is true only when a moderator removed someone else's comment. */
    public record Result(Status status, boolean byModerator) {}

    private final CommentRepository comments;
    private final CommentVotes votes;
    private final CommentEvents events;

    public DeleteComment(CommentRepository comments, CommentVotes votes, CommentEvents events) {
        this.comments = comments;
        this.votes = votes;
        this.events = events;
    }

    @Override
    protected Result execute(Input input) {
        String memeId = input.memeId();
        String commentId = input.commentId();
        UserId caller = input.caller();
        boolean callerIsModerator = input.callerIsModerator();
        // the address is a comment IN a thread, so the thread is part of it: a comment hanging
        // under another meme is not at this address, and confirming a deletion against it would
        // have every cache, log and audit record the wrong conversation
        Optional<Comment> comment = comments.find(commentId)
                .filter(found -> found.memeId().equals(memeId));
        if (comment.isEmpty()) {
            return new Result(Status.NO_SUCH_COMMENT, false);
        }
        boolean isAuthor = comment.get().isAuthoredBy(caller);
        if (!isAuthor && !callerIsModerator) {
            return new Result(Status.FORBIDDEN, false);
        }
        votes.purgeComment(commentId);
        comments.delete(commentId);
        events.commentsDeleted(memeId, List.of(commentId));
        return new Result(Status.DELETED, !isAuthor);
    }
}

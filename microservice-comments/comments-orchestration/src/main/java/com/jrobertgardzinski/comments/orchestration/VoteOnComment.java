package com.jrobertgardzinski.comments.orchestration;

import com.jrobertgardzinski.comments.domain.CommentRepository;
import com.jrobertgardzinski.comments.domain.CommentVotes;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.voting.VoteDirection;
import com.jrobertgardzinski.voting.VoteTally;
import com.jrobertgardzinski.voting.Voting;

import java.util.function.Supplier;

/**
 * Casts a voter's vote on a comment — the toggle semantics come from the voting library; this
 * scenario anchors them to a comment that exists under the given meme.
 *
 * <p>All or nothing: the question "is there such a comment here" and the ballot it allows are one
 * transaction, and so are the toggle's read of the previous ballot and its write of the next.
 */
public final class VoteOnComment extends AllOrNothing<VoteOnComment.Input, VoteOnComment.Result> {

    /**
     * @param voter     who votes; the ballot is keyed by the id in its wire form
     * @param direction the voter's word, read here: a word that names no direction is refused by
     *                  name, before the comment is asked about
     */
    public record Input(String memeId, String commentId, UserId voter, Supplier<VoteDirection> direction) {
    }

    public sealed interface Result {

        record Tallied(VoteTally tally) implements Result {
        }

        record NoSuchComment() implements Result {
        }

        record UnreadableDirection() implements Result {
        }
    }

    private final CommentRepository commentRepository;
    private final Voting voting;

    public VoteOnComment(CommentRepository commentRepository, CommentVotes commentVotes) {
        this.commentRepository = commentRepository;
        this.voting = new Voting(commentVotes);
    }

    @Override
    protected Result execute(Input input) {
        VoteDirection direction;
        try {
            direction = input.direction().get();
        } catch (IllegalArgumentException unreadable) {
            return new Result.UnreadableDirection();
        }
        try {
            return commentRepository.find(input.commentId())
                    .filter(comment -> comment.memeId().equals(input.memeId()))
                    .<Result>map(comment -> new Result.Tallied(
                            voting.toggle(input.commentId(), input.voter().toString(), direction)))
                    .orElseGet(Result.NoSuchComment::new);
        } catch (CommentVotes.UnknownComment deletedMidVote) {
            // the comment passed the check above but was deleted before the ballot landed (the
            // store's foreign key caught it) — same outcome as failing the check: no such comment
            return new Result.NoSuchComment();
        }
    }
}

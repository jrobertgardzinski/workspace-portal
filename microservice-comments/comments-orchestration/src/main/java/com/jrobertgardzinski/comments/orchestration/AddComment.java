package com.jrobertgardzinski.comments.orchestration;

import com.jrobertgardzinski.comments.domain.Comment;
import com.jrobertgardzinski.comments.domain.CommentRepository;
import com.jrobertgardzinski.comments.usecase.MemeDirectory;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.StepByStep;
import com.jrobertgardzinski.orchestration.transaction.Transactions;

import java.util.UUID;

/**
 * Adds a comment to a meme the meme service confirms exists.
 *
 * <p>Step by step, and only one of the steps is this service's: the meme service is asked over
 * the network first, OUTSIDE any transaction of this one — a database connection held across a
 * remote call that may take seconds is a pool drained by a slow neighbour — and the save is then a
 * transaction of its own. A meme deleted between the two is the meme-deletion cascade's to tidy:
 * the thread it leaves behind is deleted when {@code MEME_DELETED} arrives.
 */
public final class AddComment extends StepByStep<AddComment.Input, AddComment.Result> {

    /** @param text already judged by the boundary: not blank, and within {@link Comment#MAX_LENGTH} */
    public record Input(String memeId, UserId author, String text) {
    }

    public sealed interface Result {

        record Added(Comment comment) implements Result {
        }

        record NoSuchMeme() implements Result {
        }
    }

    private final Transactions transactions;
    private final MemeDirectory memeDirectory;
    private final CommentRepository commentRepository;

    public AddComment(Transactions transactions, MemeDirectory memeDirectory, CommentRepository commentRepository) {
        this.transactions = transactions;
        this.memeDirectory = memeDirectory;
        this.commentRepository = commentRepository;
    }

    @Override
    protected Result execute(Input input) {
        if (!memeDirectory.exists(input.memeId())) {
            return new Result.NoSuchMeme();
        }
        Comment comment = new Comment(UUID.randomUUID().toString(), input.memeId(), input.author(), input.text());
        transactions.inTransaction(() -> {
            commentRepository.save(comment);
            return null;
        });
        return new Result.Added(comment);
    }
}

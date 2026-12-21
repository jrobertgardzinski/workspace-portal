package com.jrobertgardzinski.comments.orchestration;

import com.jrobertgardzinski.comments.domain.Comment;
import com.jrobertgardzinski.comments.domain.CommentRepository;
import com.jrobertgardzinski.comments.domain.CommentText;
import com.jrobertgardzinski.comments.usecase.MemeDirectory;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.StepByStep;
import com.jrobertgardzinski.orchestration.transaction.Transactions;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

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

    /** @param text what the author wrote, or nothing when they wrote none; text that is no {@link CommentText} throws */
    public record Input(String memeId, UserId author, Supplier<Optional<CommentText>> text) {
    }

    public sealed interface Result {

        record Added(Comment comment) implements Result {
        }

        /** Nothing was written, or only blanks. */
        record MissingText() implements Result {
        }

        record TextTooLong(int maxLength) implements Result {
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
        // the text is judged before the meme service is asked: a request with nothing to say must
        // not cost a call over the network
        Optional<CommentText> text;
        try {
            text = input.text().get();
        } catch (CommentText.TooLong tooLong) {
            return new Result.TextTooLong(CommentText.MAX_LENGTH);
        }
        if (text.isEmpty()) {
            return new Result.MissingText();
        }
        if (!memeDirectory.exists(input.memeId())) {
            return new Result.NoSuchMeme();
        }
        Comment comment = new Comment(UUID.randomUUID().toString(), input.memeId(), input.author(), text.get().value());
        transactions.inTransaction(() -> {
            commentRepository.save(comment);
            return null;
        });
        return new Result.Added(comment);
    }
}

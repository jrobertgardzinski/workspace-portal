package com.jrobertgardzinski.comments.domain;

import java.util.Optional;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.test.database.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.database.InMemoryTable;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * An in-memory {@link CommentErasure} over the same comment list the repository fakes use, so a
 * test can run the saga's two phases end to end: mark, then erase — or mark, then restore.
 *
 * <p>The marks live in their own table rather than being written back onto the stored records,
 * exactly as the real schema keeps them on the row and out of every read: whatever is not marked is
 * ACTIVE, which is what {@code active_comments} says.
 *
 * <p>It rolls back with the database it is given: the marks are an {@link InMemoryTable} on it.
 * The comments are whoever handed them in's — the caller's own list, which nothing here takes back,
 * or {@link FakeCommentRepository}'s table on the same database.
 *
 * <p>Public, and this module's own test-jar publishes it: it is the one reference stand-in for
 * {@link CommentErasure}, right beside the port and {@link CommentErasureContractTest}, so a
 * consumer that needs only the erasure axis (not a full {@link CommentRepository}) never has a
 * reason to write its own.
 */
public class FakeCommentErasure implements CommentErasure {

    private final List<Comment> comments;
    private final InMemoryTable<String, Instant> marks;

    public FakeCommentErasure(FakeTransactions database, List<Comment> comments) {
        this.comments = comments;
        this.marks = new InMemoryTable<>(database);
    }

    public FakeCommentErasure(List<Comment> comments) {
        this(new FakeTransactions(), comments);
    }

    @Override
    public List<Comment> activeOf(UserId author) {
        return byAuthorId(author, false);
    }

    @Override
    public List<Comment> pendingOf(UserId author) {
        return byAuthorId(author, true);
    }

    private List<Comment> byAuthorId(UserId author, boolean marked) {
        List<Comment> found = new ArrayList<>();
        for (Comment comment : comments) {
            if (comment.authorId().equals(Optional.of(author)) && isMarked(comment.id()) == marked) {
                found.add(withMark(comment));
            }
        }
        return found;
    }


    @Override
    public void store(Comment state) {
        if (state.isPendingErasure()) {
            marks.put(state.id(), state.markedForErasureAt());
        } else {
            marks.remove(state.id());
        }
    }

    @Override
    public List<Comment> allUnder(String memeId) {
        return comments.stream()
                .filter(comment -> comment.memeId().equals(memeId))
                .map(this::withMark)
                .toList();
    }

    @Override
    public List<Comment> pendingSince(Instant cutoff) {
        return comments.stream()
                .filter(comment -> marks.find(comment.id()).map(at -> at.isBefore(cutoff)).orElse(false))
                .map(this::withMark)
                .toList();
    }

    /** Whether this comment is out of its thread right now — what a read-side assertion asks. */
    public boolean isMarked(String commentId) {
        return marks.find(commentId).isPresent();
    }

    /**
     * The reservation goes with the row it was made against — for whoever destroys that row
     * ({@link FakeCommentRepository#delete}, {@link FakeCommentRepository#deleteByMeme}).
     *
     * <p>Not a convenience: in the schema the status IS a column of the comments row, so a deleted
     * comment cannot leave a mark behind, and this class keeps the marks in a table of their own only
     * because every read has to be able to ignore them. Without this call the two part company the
     * moment anything deletes — and {@code deleteByMeme} is status-blind, exactly like the
     * adapter's cascade, so a MARKED comment really is destroyed this way — which would leave the
     * table answering {@link #isMarked} for a comment nothing holds any more.
     */
    protected void forgetMark(String commentId) {
        marks.remove(commentId);
    }

    /** The reservations, for a test that fingerprints the whole world (idempotence). */
    public Map<String, Instant> marks() {
        return Map.copyOf(marks.snapshot());
    }

    /** The stored comment with its reservation showing — what the repository axis built on
     *  top of this class ({@link FakeCommentRepository}) answers reads with. */
    protected Comment withMark(Comment comment) {
        Instant marked = marks.find(comment.id()).orElse(null);
        return marked == null
                ? comment
                : new Comment(comment.id(), comment.memeId(), comment.authorId(),
                        comment.text(), CommentStatus.PENDING_ERASURE, marked);
    }
}

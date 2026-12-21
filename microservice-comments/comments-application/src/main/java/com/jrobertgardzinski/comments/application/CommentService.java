package com.jrobertgardzinski.comments.application;

import com.jrobertgardzinski.comments.domain.CommentText;
import com.jrobertgardzinski.comments.orchestration.AddComment;
import com.jrobertgardzinski.comments.orchestration.DeleteComment;
import com.jrobertgardzinski.comments.orchestration.HideComment;
import com.jrobertgardzinski.comments.orchestration.ListComments;
import com.jrobertgardzinski.comments.orchestration.VoteOnComment;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.voting.VoteDirection;

import java.util.Locale;
import java.util.Optional;

/**
 * The bridge for a meme's thread: adding a comment, reading a page of it, voting on one, and
 * taking one down or hiding it. Words in; what comes back is what the scenario decided.
 *
 * <p>A scenario is not called, it is handed to the runner: the runner opens the transaction its
 * kind promises, and tells the metrics how it went.
 */
public final class CommentService {

    private final OrchestrationRunner runner;
    private final AddComment addComment;
    private final ListComments listComments;
    private final VoteOnComment voteOnComment;
    private final DeleteComment deleteComment;
    private final HideComment hideComment;

    public CommentService(OrchestrationRunner runner, AddComment addComment, ListComments listComments,
                          VoteOnComment voteOnComment, DeleteComment deleteComment, HideComment hideComment) {
        this.runner = runner;
        this.addComment = addComment;
        this.listComments = listComments;
        this.voteOnComment = voteOnComment;
        this.deleteComment = deleteComment;
        this.hideComment = hideComment;
    }

    /** @param text what the author wrote, when they wrote anything; text too long for a comment is refused by name */
    public AddComment.Result add(String memeId, UserId author, Optional<String> text) {
        return runner.run(
                addComment,
                new AddComment.Input(
                        memeId,
                        author,
                        () -> text.filter(written -> !written.isBlank()).map(CommentText::of)));
    }

    public ListComments.Page list(String memeId, Optional<UserId> viewer, int offset, int limit) {
        return runner.run(
                listComments,
                new ListComments.Input(
                        memeId,
                        viewer,
                        offset,
                        limit));
    }

    /** @param direction the voter's word: up or down, in any case; anything else, or nothing, is refused by name */
    public VoteOnComment.Result vote(String memeId, String commentId, UserId voter, Optional<String> direction) {
        return runner.run(
                voteOnComment,
                new VoteOnComment.Input(
                        memeId,
                        commentId,
                        voter,
                        () -> direction
                                .map(word -> VoteDirection.valueOf(word.trim().toUpperCase(Locale.ROOT)))
                                .orElseThrow(IllegalArgumentException::new)));
    }

    public DeleteComment.Result delete(String memeId, String commentId, UserId caller, boolean callerIsModerator) {
        return runner.run(
                deleteComment,
                new DeleteComment.Input(
                        memeId,
                        commentId,
                        caller,
                        callerIsModerator));
    }

    /** @param hidden the flag as the moderator stated it, when they stated one */
    public HideComment.Result hide(String memeId, String commentId, Optional<Boolean> hidden, boolean callerIsModerator) {
        return runner.run(
                hideComment,
                new HideComment.Input(
                        memeId,
                        commentId,
                        hidden,
                        callerIsModerator));
    }
}

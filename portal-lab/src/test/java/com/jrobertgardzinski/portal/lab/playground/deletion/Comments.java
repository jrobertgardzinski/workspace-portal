package com.jrobertgardzinski.portal.lab.playground.deletion;

import com.jrobertgardzinski.comments.deletion.CommentsDeletionParticipant;
import com.jrobertgardzinski.comments.domain.FakeCommentRepository;
import com.jrobertgardzinski.comments.domain.FakeCommentVotes;
import com.jrobertgardzinski.comments.orchestration.DeleteComment;
import com.jrobertgardzinski.comments.usecase.DeleteThread;
import com.jrobertgardzinski.comments.usecase.MarkUserCommentsForErasure;
import com.jrobertgardzinski.comments.usecase.PurgeUserComments;
import com.jrobertgardzinski.comments.usecase.RestoreUserComments;
import com.jrobertgardzinski.deletion.CommentsDeleted;
import com.jrobertgardzinski.deletion.MemeDeleted;
import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.purge.PurgeRule;

import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/** The comments BC: the real use cases on fake ports. */
class Comments extends ContentService {
    private final FakeCommentRepository repository;
    private final MarkUserCommentsForErasure hide;
    private final RestoreUserComments restore;
    private final PurgeUserComments destroy;
    private final CommentsDeletionParticipant cascade;
    private final DeleteComment deleteComment;

    Comments(Process process, Consumer<Object> publish) {
        super(process);
        repository = new FakeCommentRepository(process.database);
        hide = new MarkUserCommentsForErasure(repository, Clock.systemUTC());
        restore = new RestoreUserComments(repository);
        var votes = new FakeCommentVotes(process.database);
        destroy = new PurgeUserComments(repository, repository, votes, new PurgeRule.Delete());
        cascade = new CommentsDeletionParticipant(new DeleteThread(repository, repository, votes),
                (memeId, commentIds) -> publish.accept(CommentsDeleted.of(memeId, List.copyOf(commentIds)).orElseThrow()),
                process.database);
        deleteComment = new DeleteComment(repository, votes); // takes no CommentEvents: it tells nobody
    }

    @Override
    void post(UserId author) {
        String somebodysMeme = UUID.randomUUID().toString();
        write(somebodysMeme, author);
    }

    String write(String memeId, UserId author) {
        String commentId = UUID.randomUUID().toString();
        repository.wrote(commentId, memeId, author);
        return commentId;
    }

    void deleteComment(String memeId, String commentId, UserId author) {
        new OrchestrationRunner(process.database)
                .run(deleteComment, new DeleteComment.Input(memeId, commentId, author, false));
    }

    /** The meme is gone, so its thread goes. */
    void on(MemeDeleted event) {
        cascade.handle(event);
    }

    boolean has(String commentId) {
        return repository.find(commentId).isPresent();
    }

    @Override
    boolean hasVisible(UserId author) {
        return !repository.activeOf(author).isEmpty();
    }

    @Override
    boolean hasHidden(UserId author) {
        return !repository.pendingOf(author).isEmpty();
    }

    @Override
    void hiding(UserId leaver) {
        hide.execute(leaver);
    }

    @Override
    void restoring(UserId leaver) {
        restore.execute(leaver);
    }

    @Override
    void destroying(UserId leaver) {
        destroy.execute(leaver, Optional.empty());
    }
}

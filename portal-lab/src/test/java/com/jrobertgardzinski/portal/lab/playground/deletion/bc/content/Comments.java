package com.jrobertgardzinski.portal.lab.playground.deletion.bc.content;

import com.jrobertgardzinski.closure.ClosureCommand;
import com.jrobertgardzinski.comments.closure.CommentsClosureParticipant;
import com.jrobertgardzinski.comments.deletion.CommentsDeletionParticipant;
import com.jrobertgardzinski.comments.domain.CommentEvents;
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
import com.jrobertgardzinski.observation.Observations;
import com.jrobertgardzinski.orchestration.OrchestrationRunner;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.Process;
import com.jrobertgardzinski.portal.lab.playground.deletion.bc.offboarding.SagaMessage.ContentHidden;
import com.jrobertgardzinski.purge.PurgeRule;

import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/** The comments BC: production's classes on fake ports. */
public class Comments extends ContentService {
    public static final String NAME = "comments";

    private final FakeCommentRepository repository;
    private final CommentsClosureParticipant accountDeletion;
    private final CommentsDeletionParticipant memeDeletion;
    private final DeleteComment deleteComment;

    public Comments(Process process, Consumer<Object> publish) {
        super(process);
        repository = new FakeCommentRepository(process.database);
        var votes = new FakeCommentVotes(process.database);
        CommentEvents events = (memeId, commentIds) ->
                publish.accept(CommentsDeleted.of(memeId, List.copyOf(commentIds)).orElseThrow());
        accountDeletion = new CommentsClosureParticipant(
                new MarkUserCommentsForErasure(repository, Clock.systemUTC()),
                new RestoreUserComments(repository),
                new PurgeUserComments(repository, repository, votes, new PurgeRule.Delete()),
                events,
                (sagaId, leaver, howMany) -> publish.accept(new ContentHidden(UUID.fromString(sagaId), leaver, NAME)),
                Observations.silent(), process.database);
        memeDeletion = new CommentsDeletionParticipant(new DeleteThread(repository, repository, votes),
                events, process.database);
        deleteComment = new DeleteComment(repository, votes); // takes no CommentEvents: it tells nobody
    }

    @Override
    public void post(UserId author) {
        Meme somebodysMeme = new Meme(UUID.randomUUID().toString());
        write(somebodysMeme, author);
    }

    public Comment write(Meme meme, UserId author) {
        String commentId = UUID.randomUUID().toString();
        repository.wrote(commentId, meme.id(), author);
        return new Comment(commentId, meme);
    }

    public void deleteComment(Comment comment, UserId author) {
        new OrchestrationRunner(process.database)
                .run(deleteComment, new DeleteComment.Input(comment.under().id(), comment.id(), author, false));
    }

    /** The meme is gone, so its thread goes. */
    public void on(MemeDeleted event) {
        memeDeletion.handle(event);
    }

    @Override
    public void on(ClosureCommand command) {
        accountDeletion.handle(command);
    }

    public boolean has(Comment comment) {
        return repository.find(comment.id()).isPresent();
    }

    @Override
    public boolean hasVisible(UserId author) {
        return !repository.activeOf(author).isEmpty();
    }

    @Override
    public boolean hasHidden(UserId author) {
        return !repository.pendingOf(author).isEmpty();
    }
}

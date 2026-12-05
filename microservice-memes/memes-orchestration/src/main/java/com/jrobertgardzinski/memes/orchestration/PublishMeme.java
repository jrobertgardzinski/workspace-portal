package com.jrobertgardzinski.memes.orchestration;

import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.memes.domain.Meme;
import com.jrobertgardzinski.memes.domain.MemeContentIndex;
import com.jrobertgardzinski.memes.domain.MemeRepository;
import com.jrobertgardzinski.memes.image.OptimizedImage;
import com.jrobertgardzinski.memes.image.WebImageOptimizer;
import com.jrobertgardzinski.memes.usecase.ObjectStore;
import com.jrobertgardzinski.orchestration.StepByStep;
import com.jrobertgardzinski.orchestration.transaction.Transactions;

import java.util.UUID;

/**
 * Publishes a meme from a raw upload: optimises the image to a browser-friendly format, then
 * claims the content — if that exact image is already stored (or a simultaneous upload beat us to
 * it), the existing meme's id is the answer and nothing new is stored; otherwise the new meme is
 * saved under the claimed id.
 *
 * <p>Step by step, and why: the claim must be VISIBLE to a simultaneous upload of the same picture
 * before the save, which on the S3 store includes a full MinIO PUT, has finished — that visibility
 * is what makes the second upload answer with the first one's id instead of storing a duplicate.
 * So the claim commits on its own (step 1), and the save commits on its own (step 2). A failed save
 * is compensated on the spot: the claim is released (in a transaction of its own) and the uploaded
 * bytes are deleted.
 *
 * <p>What this does NOT repair, found when the steps were named on 2026-12-05: a process that dies
 * between the two commits leaves a claim with no meme, and every later upload of that picture
 * answers with the id of a meme that never existed. Nothing sweeps such a claim. It was true before
 * the steps were named as well; it is left for the transactions work (one transaction over claim
 * and save would close it, at the price of holding the claim's unique key across the PUT).
 */
public final class PublishMeme extends StepByStep<PublishMeme.Input, PublishMeme.Result> {

    // JDK System.Logger, not SLF4J — this module is deliberately framework-free
    private static final System.Logger LOG = System.getLogger(PublishMeme.class.getName());

    /**
     * @param author the uploader, as an id. A token without one predates the cutover and is nobody
     *               here, so the gate refuses it before this is ever run.
     */
    public record Input(byte[] rawImage, UserId author) {
    }

    public sealed interface Result {

        String memeId();

        /** A new meme, stored under this id. */
        record Published(String memeId) implements Result {
        }

        /** The picture is already up under this id; nothing new was stored. */
        record AlreadyUp(String memeId) implements Result {
        }
    }

    private final Transactions transactions;
    private final WebImageOptimizer optimizer;
    private final MemeRepository repository;
    private final MemeContentIndex contentIndex;
    private final ObjectStore objects;

    public PublishMeme(Transactions transactions, WebImageOptimizer optimizer, MemeRepository repository,
                       MemeContentIndex contentIndex, ObjectStore objects) {
        this.transactions = transactions;
        this.optimizer = optimizer;
        this.repository = repository;
        this.contentIndex = contentIndex;
        this.objects = objects;
    }

    @Override
    protected Result execute(Input input) {
        OptimizedImage optimized = optimizer.optimize(input.rawImage());
        String candidate = UUID.randomUUID().toString();
        String owner = transactions.inTransaction(() -> contentIndex.claim(optimized.data(), candidate));
        if (!owner.equals(candidate)) {
            return new Result.AlreadyUp(owner);
        }
        try {
            transactions.inTransaction(() -> {
                repository.save(new Meme(candidate, input.author(), optimized.format(), optimized.data()));
                return null;
            });
        } catch (RuntimeException saveFailed) {
            // compensate the won claim, or the hash stays owned by a meme that never got stored and
            // every future upload of this picture dedups into a ghost. Best-effort like every
            // compensation: if the release ALSO fails (the same dead DB, usually), it must neither
            // mask why the publish failed nor stop the blob cleanup below — log it, pin it to the
            // original as suppressed, move on.
            try {
                transactions.inTransaction(() -> {
                    contentIndex.remove(candidate);
                    return null;
                });
            } catch (RuntimeException removeFailed) {
                LOG.log(System.Logger.Level.WARNING,
                        "publish of " + candidate + " failed and its content claim could not be"
                                + " released — identical re-uploads will dedup into a ghost", removeFailed);
                saveFailed.addSuppressed(removeFailed);
            }
            // ... and the uploaded bytes, for the same reason: on S3/filesystem the repository's
            // objects.put happens inside the save's transaction but outside its reach — a rollback
            // (or a commit that fails AFTER the bytes went up) takes the row back and leaves the
            // blob orphaned under an id nothing will ever reference. The transaction is over by
            // now, so this delete runs immediately, not parked after-commit; on a never-written key
            // every adapter's delete is a no-op, so compensating is safe even when the failure
            // struck before the upload.
            deleteUploadedBytesBestEffort(candidate);
            throw saveFailed;
        }
        return new Result.Published(candidate);
    }

    /** Best-effort: a failed cleanup is logged, never allowed to mask why the publish failed. */
    private void deleteUploadedBytesBestEffort(String memeId) {
        try {
            objects.delete(memeId);
        } catch (RuntimeException cleanupFailed) {
            LOG.log(System.Logger.Level.WARNING,
                    "publish of " + memeId + " failed and its uploaded bytes could not be removed"
                            + " — orphaned blob left in the object store", cleanupFailed);
        }
    }
}

package com.jrobertgardzinski.memes.orchestration;

import com.jrobertgardzinski.memes.domain.Meme;
import com.jrobertgardzinski.memes.domain.MemeRepository;

import com.jrobertgardzinski.memes.usecase.ImageEncoder;
import com.jrobertgardzinski.memes.usecase.ObjectStore;
import com.jrobertgardzinski.orchestration.StepByStep;
import com.jrobertgardzinski.orchestration.transaction.Transactions;

import java.util.Optional;

/**
 * Serves a meme's image in the best format the caller accepts: WebP when they asked for it and the
 * encoder can produce it (cached in the {@link ObjectStore} under a per-meme WebP key, so it is
 * encoded once), otherwise the stored PNG. The decision — negotiate, cache, fall back — lives here,
 * not in the web boundary.
 *
 * <p>Step by step, though it only reads what the caller sees: the WebP it encodes is written to
 * the store as a cache, and on the database store that write is a write. The row questions (does
 * the meme still exist) are read-only transactions of their own; the bytes are fetched outside any
 * transaction, so no database connection is held across a download from S3.
 */
public final class ServeMeme extends StepByStep<ServeMeme.Input, ServeMeme.Result> {

    // JDK System.Logger, not SLF4J — this module is deliberately framework-free
    private static final System.Logger LOG = System.getLogger(ServeMeme.class.getName());

    /** The bytes to serve and the content type they carry. */
    public record Image(byte[] data, String contentType) {}

    /** @param wantsWebp whether the caller's Accept header names WebP */
    public record Input(String memeId, boolean wantsWebp) {
    }

    public sealed interface Result {

        record Served(Image image) implements Result {
        }

        /** No such meme, or a meme whose picture the active store does not hold. */
        record NoPicture() implements Result {
        }
    }

    private final Transactions transactions;

    private final MemeRepository memes;
    private final ObjectStore objects;
    private final ImageEncoder encoder;

    public ServeMeme(Transactions transactions, MemeRepository memes, ObjectStore objects, ImageEncoder encoder) {
        this.transactions = transactions;
        this.memes = memes;
        this.objects = objects;
        this.encoder = encoder;
    }

    @Override
    protected Result execute(Input input) {
        return serve(input.memeId(), input.wantsWebp())
                .<Result>map(Result.Served::new)
                .orElseGet(Result.NoPicture::new);
    }

    private Optional<Image> serve(String memeId, boolean wantsWebp) {
        // The gate is exists(), not find() — the same order MakeThumbnail spells out: the cheap,
        // indexed row question first, the expensive remote blob only when the RESPONSE needs it.
        // With find() as the gate, every WebP cache hit still pulled the full PNG out of
        // MinIO/S3 and threw it away.
        if (!stillThere(memeId)) {
            return Optional.empty();
        }
        String webpKey = memeId + ".webp";
        if (wantsWebp) {
            Optional<byte[]> cached = objects.get(webpKey);
            if (cached.isPresent()) {
                return Optional.of(new Image(cached.get(), "image/webp"));
            }
        }
        Optional<Meme> meme = memes.find(memeId);   // now, and only now, the bytes
        if (meme.isEmpty()) {
            // The row is there but the active store holds no object for it. 404 is the honest
            // answer to "give me this picture" — there is no picture to give. Everything that is
            // NOT the picture (metadata, votes, tags, deletion) is answered from the row and keeps
            // working, so such a meme can still be moderated and taken down.
            return Optional.empty();
        }
        byte[] png = meme.get().data();
        if (!wantsWebp) {
            return Optional.of(new Image(png, "image/png"));
        }
        return encoder.toWebp(png)
                .map(webp -> {
                    cacheBestEffort(memeId, webpKey, webp);    // encode once, then serve from cache
                    return new Image(webp, "image/webp");
                })
                .or(() -> Optional.of(new Image(png, "image/png")));   // encoder down: PNG still works
    }

    /**
     * The cache write is an optimisation, never a condition: we already hold the encoded WebP the
     * caller asked for, so a store hiccup (disk full, S3 blip) must cost the NEXT request a
     * re-encode, not this request its response.
     */
    private void cacheBestEffort(String memeId, String key, byte[] webp) {
        try {
            objects.put(key, webp);
            // Guard against the delete race: between our find() above and this put, the meme may
            // have been deleted — a variant written NOW would otherwise be orphaned forever (no
            // later delete will come for it). The deleter sweeps the variant once inside its DB
            // transaction and once more after its commit (JdbcMemeRepository.deleteById; on
            // filesystem/S3 stores the in-transaction sweep is itself deferred to after-commit),
            // so together with this re-check every interleaving is covered: a put that lands
            // before the delete's commit is taken along by the deleter's after-commit sweep; a
            // put that lands after it is caught HERE — exists() then sees the row gone and we
            // remove what we just wrote.
            if (!stillThere(memeId)) {
                objects.delete(key);
                LOG.log(System.Logger.Level.INFO,
                        "meme " + memeId + " was deleted while its WebP was being encoded — removed the freshly cached " + key);
            }
        } catch (RuntimeException cacheMiss) {
            LOG.log(System.Logger.Level.WARNING,
                    "could not cache " + key + " — serving the encoded bytes anyway", cacheMiss);
        }
    }

    /** The cheap, indexed row question, in a read-only transaction of its own. */
    private boolean stillThere(String memeId) {
        return transactions.inReadOnlyTransaction(() -> memes.exists(memeId));
    }
}

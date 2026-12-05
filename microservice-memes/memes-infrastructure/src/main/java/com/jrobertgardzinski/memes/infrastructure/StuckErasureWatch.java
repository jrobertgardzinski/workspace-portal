package com.jrobertgardzinski.memes.infrastructure;

import com.jrobertgardzinski.memes.application.ErasureBacklogService;
import com.jrobertgardzinski.memes.domain.Observation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.TransactionException;
import org.springframework.stereotype.Component;

/**
 * The clock behind {@code WatchErasureBacklog}, and nothing else: it hands the scenario to the
 * runner through {@link ErasureBacklogService}.
 *
 * <p>What it used to be: the query, the threshold, the decision and the gauge in one class in
 * infrastructure. What is left here is what genuinely belongs to a framework — a schedule, and the
 * handling of a database failure in the vocabulary of the database library.
 *
 * <p>The schedule hangs off {@code @EnableScheduling}, which this service switches on together with
 * the broker (the outbox config). That is the right coupling rather than an accident: without a
 * broker there is no saga, so there are no marks and nothing to watch.
 */
@Component
class StuckErasureWatch {

    private static final Logger LOG = LoggerFactory.getLogger(StuckErasureWatch.class);

    private final ErasureBacklogService watchBacklog;

    StuckErasureWatch(ErasureBacklogService watchBacklog) {
        this.watchBacklog = watchBacklog;
    }

    @Scheduled(fixedDelayString = "${memes.erasure.watch-interval-ms:60000}")
    void watch() {
        Observation.ErasureBacklog backlog;
        try {
            backlog = watchBacklog.watch();
        } catch (DataAccessException | TransactionException unreadable) {
            // TransactionException too: the scenario reads in a transaction of its own now, and a
            // database that cannot even open one says so in the transaction manager's vocabulary
            // the same judgement as PendingBlobDeleteSweep's: a register we cannot read is loud,
            // never fatal. Nothing is stated, so the gauge keeps its last value — reporting zero
            // would turn a failed read into "the backlog is clear"
            LOG.error("could not read the erasure backlog — the gauge keeps its last value", unreadable);
            return;
        }
        if (backlog.marked() == 0) {
            return;   // the normal case: sagas close within minutes
        }
        LOG.warn("{} meme(s) have been marked for erasure for longer than the tolerance — the"
                        + " oldest for {}. Their account-deletion saga never sent its closure"
                        + " command, so this content is hidden but NOT erased. Nothing here will"
                        + " delete it on a timer: re-drive the saga from microservice-offboarding,"
                        + " or compensate it",
                backlog.marked(), backlog.oldest());
    }
}

package com.jrobertgardzinski.portal.lab.laws;

import com.jrobertgardzinski.portal.lab.world.Snapshot;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The promises of {@code specs-2/closing-an-account.feature}, each a Rule title, as checks on what
 * a run left behind. A law does not know any design: it compares the state now with the seeded one.
 *
 * <p>The sentences a broken law writes go into the outcomes file, which is a document for the
 * owner, so they are in Polish.
 */
public enum Law {

    /**
     * Checked after the scenario and after every delivery: while alice's account is there, nothing
     * of hers is destroyed — no meme, comment or saved reference gone from storage, no ballot
     * withdrawn. Hidden is not destroyed.
     */
    P1("The account goes last, and nothing is destroyed before it") {
        @Override
        public Optional<String> brokenBy(Snapshot seeded, List<Snapshot> before, Snapshot now) {
            if (!now.accountExists()) {
                return Optional.empty();
            }
            List<String> destroyed = new ArrayList<>();
            lost(destroyed, "memów", seeded.memesHeld(), now.memesHeld());
            lost(destroyed, "komentarzy", seeded.commentsHeld(), now.commentsHeld());
            lost(destroyed, "referencji", seeded.referencesHeld(), now.referencesHeld());
            lost(destroyed, "głosów", seeded.ballots(), now.ballots());
            return destroyed.isEmpty()
                    ? Optional.empty()
                    : Optional.of("konto jest, a zniszczono: " + String.join(", ", destroyed));
        }
    },

    /**
     * Checked when a run in which something went wrong — the account refused, a part was late, a
     * command was not sent — has finished with the account still there: alice can sign in again
     * — her account is there and not locked — and everything of hers is where it was: content in
     * sight, nothing left hidden, ballots, second factor, recovery codes and mailed links (decided
     * 12.12, plan §9.4). Sessions are not part of it: every multi-step design revokes them when it
     * locks the account, and none brings them back.
     */
    P2("If the account cannot go, everything that was hidden comes back") {
        @Override
        public Optional<String> brokenBy(Snapshot seeded, List<Snapshot> before, Snapshot now) {
            List<String> missing = new ArrayList<>();
            if (!now.accountExists()) {
                missing.add("konta nie ma");
            } else if (now.accountLocked()) {
                missing.add("konto zostało zablokowane");
            }
            differs(missing, "widocznych memów", seeded.memesVisible(), now.memesVisible());
            differs(missing, "ukrytych memów", seeded.memesHidden(), now.memesHidden());
            differs(missing, "widocznych komentarzy", seeded.commentsVisible(), now.commentsVisible());
            differs(missing, "ukrytych komentarzy", seeded.commentsHidden(), now.commentsHidden());
            differs(missing, "widocznych referencji", seeded.referencesVisible(), now.referencesVisible());
            differs(missing, "ukrytych referencji", seeded.referencesHidden(), now.referencesHidden());
            differs(missing, "głosów", seeded.ballots(), now.ballots());
            differs(missing, "drugich składników", seeded.factors(), now.factors());
            differs(missing, "kodów odzyskiwania", seeded.recoveryCodes(), now.recoveryCodes());
            if (seeded.mailedLink() && !now.mailedLink()) {
                missing.add("link z maila przepadł");
            }
            return missing.isEmpty()
                    ? Optional.empty()
                    : Optional.of("konto zostało, a nie wróciło: " + String.join(", ", missing));
        }
    },

    /**
     * Checked after the scenario and after every delivery: once alice's account has been seen gone,
     * it is never seen again — whatever happens to her content afterwards.
     */
    P3("Once the account is gone it does not come back, whatever happens to the content afterwards") {
        @Override
        public Optional<String> brokenBy(Snapshot seeded, List<Snapshot> before, Snapshot now) {
            boolean wentBefore = before.stream().anyMatch(snapshot -> !snapshot.accountExists());
            return wentBefore && now.accountExists()
                    ? Optional.of("konto zniknęło i wróciło")
                    : Optional.empty();
        }
    };

    private final String rule;

    Law(String rule) {
        this.rule = rule;
    }

    /** The Rule title in specs-2 this law stands for. */
    public String rule() {
        return rule;
    }

    /**
     * What is broken, said in one sentence, or empty when {@code now} keeps the law.
     *
     * @param before every state observed earlier in the run, the seeded one first
     */
    public abstract Optional<String> brokenBy(Snapshot seeded, List<Snapshot> before, Snapshot now);

    private static void lost(List<String> into, String what, int seeded, int now) {
        if (now < seeded) {
            into.add((seeded - now) + " z " + seeded + " " + what);
        }
    }

    private static void differs(List<String> into, String what, int seeded, int now) {
        if (now != seeded) {
            into.add(what + " " + now + " zamiast " + seeded);
        }
    }
}

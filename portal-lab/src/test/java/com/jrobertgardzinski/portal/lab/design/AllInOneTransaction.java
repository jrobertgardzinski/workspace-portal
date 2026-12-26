package com.jrobertgardzinski.portal.lab.design;

import com.jrobertgardzinski.identity.UserId;
import com.jrobertgardzinski.portal.lab.world.World;
import com.jrobertgardzinski.security.domain.vo.AccountClosure;
import com.jrobertgardzinski.security.usecase.account.BeginAccountDeletion;
import com.jrobertgardzinski.security.usecase.account.ContentPurge;

/**
 * Design A, "all at once": the whole closure in the transaction {@code StartAccountDeletion}
 * already holds on identity's database.
 *
 * <p>Each part hides and then destroys alice's share — the product has no "delete everything" use
 * case, and destroying alone erases only what was hidden — and then the product's own
 * identity-only branch of {@link BeginAccountDeletion} ({@code awaitPortalPurge=false}) deletes the
 * account and says goodbye through the outbox. Using that branch rather than a bare DeleteAccount
 * keeps A's cost honest.
 *
 * <p>Alice's id is read before the account goes, and the rule is stated, not defaulted: an owner's
 * closure keeps nothing, while the default rule for comments is to anonymise the author.
 *
 * <p>A needs every part in one database. Where a part has its own, the architecture refuses the first
 * write there while identity's transaction is open, and the whole closure rolls back.
 */
public final class AllInOneTransaction implements ContentPurge {

    public static final String NAME = "A";

    private final World world;
    private final BeginAccountDeletion deleteAtOnce;

    public AllInOneTransaction(World world) {
        this.world = world;
        this.deleteAtOnce = world.identity().beginAccountDeletion(false);
    }

    @Override
    public void begin(AccountClosure closure) {
        UserId leaver = world.identity().accounts().findBy(closure.target()).orElseThrow().id();

        world.memes().hide(leaver);
        world.memes().destroy(leaver);
        world.comments().hide(leaver);
        world.comments().destroy(leaver);
        world.collections().hide(leaver);
        world.collections().destroy(leaver);

        deleteAtOnce.execute(closure);
    }
}

package com.jrobertgardzinski.portal.lab.world;

import com.jrobertgardzinski.orchestration.test.FakeTransactions;
import com.jrobertgardzinski.orchestration.test.InMemoryTable;
import com.jrobertgardzinski.security.domain.vo.StepUpAction;
import com.jrobertgardzinski.security.usecase.mfa.SessionElevation;

/**
 * A step-up a session has earned, kept in a table of identity's database. The port's promise is
 * that using one up rolls back with the transaction that used it, so the double that publishes
 * nothing elsewhere (a set in security-application's tests) would not do: here a refused closure
 * must leave the elevation where it was.
 */
final class TableElevations implements SessionElevation {

    private final InMemoryTable<String, Boolean> granted;

    TableElevations(FakeTransactions database) {
        this.granted = new InMemoryTable<>(database);
    }

    @Override
    public void elevate(String accessToken, StepUpAction action) {
        granted.put(key(accessToken, action), true);
    }

    @Override
    public boolean consume(String accessToken, StepUpAction action) {
        String key = key(accessToken, action);
        if (granted.find(key).isEmpty()) {
            return false;
        }
        granted.remove(key);
        return true;
    }

    boolean holds(String accessToken, StepUpAction action) {
        return granted.find(key(accessToken, action)).isPresent();
    }

    private static String key(String accessToken, StepUpAction action) {
        return action + " " + accessToken;
    }
}

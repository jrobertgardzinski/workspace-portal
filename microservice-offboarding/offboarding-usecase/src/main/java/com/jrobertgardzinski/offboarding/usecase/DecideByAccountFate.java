package com.jrobertgardzinski.offboarding.usecase;

import com.jrobertgardzinski.offboarding.domain.AccountFate;
import com.jrobertgardzinski.offboarding.domain.Decided;
import com.jrobertgardzinski.offboarding.domain.SagaStore;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Identity said what became of the account: the first word on it decides the case, for good. */
public class DecideByAccountFate {

    private final SagaStore sagas;

    public DecideByAccountFate(SagaStore sagas) {
        this.sagas = sagas;
    }

    /** Empty when no case was waiting for this word: an unknown case, or one decided before. */
    public Optional<Decided> execute(UUID sagaId, AccountFate fate, Instant at) {
        return sagas.decide(sagaId, fate, at);
    }
}

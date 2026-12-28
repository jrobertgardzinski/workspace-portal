package com.jrobertgardzinski.portal.lab.playground.deletion.portal;

public enum Architecture {
    MONOLITH,
    MONOLITH_WITH_SEPARATE_COMMENTS,
    /**
     * The accounts serve another product too, so they keep a database of their own.
     * The rest of the portal is one process, and the two talk through the saga.
     */
    MONOLITH_WITH_SEPARATE_ACCOUNTS_AND_SAGA,
    MICROSERVICES,
    MICROSERVICES_WITH_SAGA
}

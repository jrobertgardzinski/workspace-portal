package com.jrobertgardzinski.offboarding.domain;

/** What became of the leaver's account, as identity says it. The hidden content follows it. */
public enum AccountFate {

    /** The account is deleted: the hidden content is destroyed. */
    GONE,

    /** The account was not deleted: the hidden content comes back. */
    STAYS
}

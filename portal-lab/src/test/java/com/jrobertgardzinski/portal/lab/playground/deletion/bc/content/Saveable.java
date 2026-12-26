package com.jrobertgardzinski.portal.lab.playground.deletion.bc.content;

/** What a user can put on their list. */
public sealed interface Saveable permits Meme, Comment {
    String id();
}

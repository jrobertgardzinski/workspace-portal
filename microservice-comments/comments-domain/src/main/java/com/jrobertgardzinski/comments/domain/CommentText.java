package com.jrobertgardzinski.comments.domain;

/**
 * What a comment says: something, and no more than {@link #MAX_LENGTH} characters of it — a comment
 * is a remark, not an essay. Whether anything was written at all is asked before this type: the
 * application layer holds text nobody sent as an empty Optional.
 */
public record CommentText(String value) {

    /** The longest a comment may be. A hard domain rule, not server policy. */
    public static final int MAX_LENGTH = 2000;

    /** Told apart from a blank text, because the author is told the limit. */
    public static final class TooLong extends IllegalArgumentException {

        private TooLong() {
            super("a comment is at most " + MAX_LENGTH + " characters");
        }
    }

    public CommentText {
        if (value.isBlank()) {
            throw new IllegalArgumentException("text must not be blank");
        }
        if (value.length() > MAX_LENGTH) {
            throw new TooLong();
        }
    }

    public static CommentText of(String raw) {
        return new CommentText(raw);
    }
}

package dev.codereview;

/** A problem the user can act on. The text is shown on the page, so it must never contain a secret. */
public class ReviewException extends RuntimeException {

    private final transient Text text;

    public ReviewException(Text text) {
        this(text, null);
    }

    public ReviewException(Text text, Throwable cause) {
        super(text.toString(), cause);
        this.text = text;
    }

    public Text text() {
        return text;
    }
}

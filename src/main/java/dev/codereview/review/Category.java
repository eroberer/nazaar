package dev.codereview.review;

import dev.codereview.Text;
import java.util.Locale;
/** The kind of problem, ordered from most to least urgent. */
public enum Category {
    CRITICAL, REGRESSION, PERFORMANCE, BEST_PRACTICE;

    public Text label() {
        return Text.of("category." + name());
    }

    /** The name used in the stylesheet, such as {@code best-practice}. */
    public String cssClass() {
        return name().toLowerCase(Locale.ROOT).replace('_', '-');
    }
}

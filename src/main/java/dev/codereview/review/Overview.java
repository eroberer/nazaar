package dev.codereview.review;

import dev.codereview.Text;
/**
 * What a pull request changes, in a sentence or two.
 *
 * @param effort how much work it is for a person to review; null when the model did not say
 */
public record Overview(String text, Effort effort) {

    /** Ordered from least to most work. */
    public enum Effort {
        LOW, MEDIUM, HIGH;

        public Text label() {
            return Text.of("effort." + name());
        }
    }
}

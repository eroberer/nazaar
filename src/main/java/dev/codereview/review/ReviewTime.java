package dev.codereview.review;

import dev.codereview.Text;
import java.time.Duration;

/**
 * How long a review took.
 *
 * @param reading reading from Bitbucket and finding related classes
 * @param model   waiting for the model
 */
public record ReviewTime(Duration reading, Duration model) {

    /** Such as "Took 48 s: 2 s for reading, 46 s for the LLM". */
    public Text label() {
        long read = Math.round(reading.toMillis() / 1000.0);
        long asked = Math.round(model.toMillis() / 1000.0);
        return Text.of("result.time", read + asked, read, asked);
    }
}

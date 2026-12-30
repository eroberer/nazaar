package dev.codereview.web;

import static org.assertj.core.api.Assertions.assertThat;

import dev.codereview.ReviewException;
import dev.codereview.Text;
import dev.codereview.review.Progress;
import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

class ReviewStreamTest {

    private static final Locale TURKISH = Locale.forLanguageTag("tr");

    private final ReviewStream stream = new ReviewStream();

    @AfterEach
    void stop() {
        stream.stop();
    }

    @Test
    void sendsProgressAndThenTheResult() throws IOException {
        MockHttpServletResponse response = new MockHttpServletResponse();

        stream.send(response, TURKISH, (progress, soFar) -> {
            progress.accept(Progress.reading("Ödeme"));
            progress.accept(Progress.waitingForModel(1, 3));
            soFar.accept(() -> "<p>");
            return "<p>\n</p>";
        });

        assertThat(new String(response.getContentAsByteArray(), "UTF-8").lines()).containsExactly(
                "{\"step\":\"READING\",\"title\":\"Ödeme\",\"done\":0,\"parts\":0,\"elapsed\":0}",
                "{\"step\":\"MODEL\",\"title\":null,\"done\":1,\"parts\":3,\"elapsed\":0}",
                "{\"partial\":\"<p>\"}",
                "{\"html\":\"<p>\\n</p>\"}");
    }

    @Test
    void explainsAFailureWithoutUnexpectedDetails() throws IOException {
        MockHttpServletResponse known = new MockHttpServletResponse();
        stream.send(known, TURKISH, (progress, soFar) -> {
            throw new ReviewException(Text.of("error.stopped"));
        });
        MockHttpServletResponse unexpected = new MockHttpServletResponse();
        stream.send(unexpected, Locale.ENGLISH, (progress, soFar) -> {
            throw new IllegalStateException("internal");
        });

        assertThat(new String(known.getContentAsByteArray(), "UTF-8")).contains("{\"error\":\"İnceleme durduruldu.\"}");
        assertThat(unexpected.getContentAsString()).contains("Something went wrong").doesNotContain("internal");
    }

    @Test
    void stopsTheReviewWhenTheUserCancels() throws Exception {
        CountDownLatch stopped = new CountDownLatch(1);
        MockHttpServletResponse closed = new MockHttpServletResponse() {
            @Override
            public void flushBuffer() {
                throw new java.io.UncheckedIOException(new IOException("closed"));
            }
        };

        try {
            stream.send(closed, TURKISH, (progress, soFar) -> {
                try {
                    Thread.sleep(20_000);
                } catch (InterruptedException e) {
                    stopped.countDown();
                }
                return "";
            });
        } catch (java.io.UncheckedIOException e) {
            // The mock cannot throw the checked exception that a real connection throws.
        }

        assertThat(stopped.await(5, TimeUnit.SECONDS)).isTrue();
    }
}

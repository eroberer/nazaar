package dev.codereview.web;

import dev.codereview.ReviewException;
import dev.codereview.Text;
import dev.codereview.review.Progress;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends a running review to the page as lines of JSON: its progress, the result so far as {@code partial}, and at the
 * end either {@code html} or {@code error}. An empty line goes out every second. It keeps the connection open, and it
 * fails once the user has cancelled, which stops the review.
 */
@Component
class ReviewStream {

    private static final Logger log = LoggerFactory.getLogger(ReviewStream.class);
    private static final byte[] NEW_LINE = {'\n'};
    /** Each open connection takes one of the web server's 200 threads. The rest stay free for the pages. */
    private static final int MAX_CONNECTIONS = 150;

    private final JsonMapper json = JsonMapper.builder().build();
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final Semaphore connections = new Semaphore(MAX_CONNECTIONS);

    private record Partial(Supplier<String> html) {
    }

    /**
     * @param language of the error, if there is one
     * @param review   reports its progress and the HTML of the result so far, which is made only when it is sent, and returns the HTML of the result
     */
    void send(HttpServletResponse response, Locale language,
              BiFunction<Consumer<Progress>, Consumer<Supplier<String>>, String> review) throws IOException {
        response.setContentType("application/x-ndjson");
        response.setHeader("Cache-Control", "no-store");
        if (!connections.tryAcquire()) {
            write(response, Map.of("error", Text.of("error.busy").in(language)));
            return;
        }
        try {
            follow(response, language, review);
        } finally {
            connections.release();
        }
    }

    private void write(HttpServletResponse response, Object message) throws IOException {
        Object shown = message instanceof Partial partial ? Map.of("partial", partial.html().get()) : message;
        response.getOutputStream().write(json.writeValueAsString(shown).getBytes(StandardCharsets.UTF_8));
        response.getOutputStream().write(NEW_LINE);
        response.flushBuffer();
    }

    private void follow(HttpServletResponse response, Locale language,
                        BiFunction<Consumer<Progress>, Consumer<Supplier<String>>, String> review) {
        BlockingQueue<Object> messages = new LinkedBlockingQueue<>();
        Future<?> running = executor.submit(() -> messages.add(run(language, review, messages)));
        try {
            Object message;
            do {
                message = messages.poll(1, TimeUnit.SECONDS);
                if (message != null) {
                    write(response, message);
                } else {
                    response.getOutputStream().write(NEW_LINE);
                    response.flushBuffer();
                }
            } while (message == null || message instanceof Progress || message instanceof Partial);
        } catch (IOException e) {
            log.info("The user cancelled the review.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            running.cancel(true);
        }
    }

    private static Map<String, String> run(Locale language, BiFunction<Consumer<Progress>, Consumer<Supplier<String>>, String> review,
                                           BlockingQueue<Object> messages) {
        try {
            return Map.of("html", review.apply(messages::add, html -> {
                // On a slow connection, only the newest result is worth sending. Older ones would pile up in memory.
                messages.removeIf(Partial.class::isInstance);
                messages.add(new Partial(html));
            }));
        } catch (ReviewException e) {
            if (!Thread.currentThread().isInterrupted()) {
                log.warn("Review failed: {}", e.getMessage(), e.getCause());
            }
            return Map.of("error", e.text().in(language));
        } catch (RuntimeException | Error e) {
            log.error("Review failed", e);
            return Map.of("error", Text.of("error.unexpected").in(language));
        }
    }

    @PreDestroy
    void stop() {
        executor.shutdownNow();
    }
}

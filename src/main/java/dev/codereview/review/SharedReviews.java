package dev.codereview.review;

import dev.codereview.Language;
import dev.codereview.ReviewException;
import dev.codereview.Text;
import dev.codereview.pullrequest.PullRequestRef;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.function.Function;
import org.springframework.stereotype.Component;

/**
 * Runs a review once when several users ask for the same one at the same time. Everyone sees its progress. It stops
 * when the last of them has cancelled.
 */
@Component
class SharedReviews {

    record Key(PullRequestRef ref, String commit, Language language) {
    }

    /** One user who waits for a review. */
    record Watcher(Consumer<Progress> progress, Consumer<ReviewResult> soFar) {
    }

    private static final class Running {

        private final List<Watcher> watchers = new ArrayList<>();
        private final CompletableFuture<ReviewResult> result = new CompletableFuture<>();
        private Future<?> task;
        private Progress progress;
        private ReviewResult soFar;

        private synchronized void join(Watcher watcher) {
            watchers.add(watcher);
            if (progress != null) {
                watcher.progress().accept(progress);
            }
            if (soFar != null) {
                watcher.soFar().accept(soFar);
            }
        }

        private synchronized boolean leave(Watcher watcher) {
            watchers.remove(watcher);
            return watchers.isEmpty();
        }

        private synchronized void tell(Progress next) {
            progress = next;
            watchers.forEach(watcher -> watcher.progress().accept(next));
        }

        private synchronized void tell(ReviewResult next) {
            soFar = next;
            watchers.forEach(watcher -> watcher.soFar().accept(next));
        }
    }

    private final Map<Key, Running> running = new HashMap<>();
    private final ExecutorService executor = Executors.newCachedThreadPool();

    /** @param review does the work, unless the same review is running already */
    ReviewResult get(Key key, Watcher watcher, Function<Watcher, ReviewResult> review) {
        Running shared;
        boolean startedHere = false;
        synchronized (running) {
            shared = running.get(key);
            if (shared == null) {
                startedHere = true;
                shared = new Running();
                running.put(key, shared);
                Running started = shared;
                shared.task = executor.submit(() -> run(key, started, review));
            }
            shared.join(watcher);
        }
        try {
            return shared.result.get();
        } catch (ExecutionException e) {
            if (!startedHere) {
                // It failed for another user, whose token or key may be the reason.
                return get(key, watcher, review);
            }
            throw e.getCause() instanceof RuntimeException known ? known : new IllegalStateException(e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ReviewException(Text.of("error.stopped"), e);
        } finally {
            synchronized (running) {
                if (shared.leave(watcher) && !shared.result.isDone()) {
                    running.remove(key, shared);
                    shared.task.cancel(true);
                }
            }
        }
    }

    private void run(Key key, Running shared, Function<Watcher, ReviewResult> review) {
        ReviewResult result = null;
        Throwable failure = null;
        try {
            result = review.apply(new Watcher(shared::tell, shared::tell));
        } catch (RuntimeException | Error e) {
            failure = e;
        }
        synchronized (running) {
            running.remove(key, shared);
        }
        if (failure == null) {
            shared.result.complete(result);
        } else {
            shared.result.completeExceptionally(failure);
        }
    }

    @PreDestroy
    void stop() {
        executor.shutdownNow();
    }
}

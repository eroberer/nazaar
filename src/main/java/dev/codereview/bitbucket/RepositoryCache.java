package dev.codereview.bitbucket;

import dev.codereview.Text;
import dev.codereview.pullrequest.PullRequest.ProjectSkill;
import jakarta.annotation.PreDestroy;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * Keeps the last used repositories in memory, and lets reviews that need the same one at the same time share it. Ask
 * for a copy only after Bitbucket has shown the user a pull request in that repository, because the cache itself does
 * not know who may read what.
 */
@Component
class RepositoryCache {

    /** Leaves most of the memory to the reviews. A copy that is dropped here can be read again from the disk. */
    private static final long MAX_CHARACTERS = Math.min(100_000_000, Runtime.getRuntime().maxMemory() / 8);
    private static final int MAX_READS = 4;

    /** A commit never changes, so a copy never becomes outdated. */
    record Key(String server, String projectKey, String repository, String commit) {
    }

    /**
     * @param skillWarnings the skills that could not be read
     * @param complete      whether everything was read before the size or time limit
     */
    record Copy(List<ProjectSkill> skills, List<Text> skillWarnings, Map<String, String> sources,
                boolean complete) {

        private long size() {
            return sources.values().stream().mapToLong(String::length).sum();
        }
    }

    private final Map<Key, CompletableFuture<Copy>> copies = new LinkedHashMap<>(16, 0.75f, true);
    // A shared read goes on when the user who started it cancels, because others may wait for it.
    private final ExecutorService executor = Executors.newFixedThreadPool(MAX_READS);

    synchronized CompletableFuture<Copy> get(Key key, Supplier<Copy> reader) {
        CompletableFuture<Copy> known = copies.get(key);
        if (known != null) {
            return known;
        }
        CompletableFuture<Copy> started = CompletableFuture.supplyAsync(reader, executor);
        copies.put(key, started);
        started.whenComplete((copy, failure) -> finished(key, started, copy));
        return started;
    }

    /** Forgets a copy that is not usable again, or else those that were not used for the longest time. */
    private synchronized void finished(Key key, CompletableFuture<Copy> read, Copy copy) {
        if (copy == null || !copy.complete()) {
            copies.remove(key, read);
            return;
        }
        long size = copies.values().stream().mapToLong(RepositoryCache::size).sum();
        for (Iterator<CompletableFuture<Copy>> oldest = copies.values().iterator();
                size > MAX_CHARACTERS && oldest.hasNext();) {
            CompletableFuture<Copy> next = oldest.next();
            if (next.isDone()) {
                size -= size(next);
                oldest.remove();
            }
        }
    }

    private static long size(CompletableFuture<Copy> read) {
        return read.isDone() && !read.isCompletedExceptionally() ? read.join().size() : 0;
    }

    @PreDestroy
    void stop() {
        executor.shutdownNow();
    }
}

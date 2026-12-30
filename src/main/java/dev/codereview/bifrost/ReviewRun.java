package dev.codereview.bifrost;

import dev.codereview.Language;
import dev.codereview.ReviewException;
import dev.codereview.Text;
import dev.codereview.bifrost.BifrostReviewer.Review;
import dev.codereview.bifrost.ReviewPrompt.Part;
import dev.codereview.pullrequest.PullRequest.RelatedFile;
import dev.codereview.review.Finding;
import dev.codereview.review.Overview;
import dev.codereview.review.Overview.Effort;
import dev.codereview.review.Progress;
import dev.codereview.review.RemovedFinding;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The requests to the model for one review. All parts are reviewed first, so that the user sees findings as early as
 * possible. Only then does the model check the findings.
 */
final class ReviewRun {

    private static final Logger log = LoggerFactory.getLogger(ReviewRun.class);
    private static final int MAX_SUMMARIES = 3;

    private final BifrostClient client;
    private final String instructions;
    private final Language language;
    private final List<PartState> parts = new ArrayList<>();
    private final List<String> skills;
    private final List<RelatedFile> related;
    private final int maxCheckLength;
    private final Consumer<Progress> progress;
    private final Consumer<Review> soFar;
    private Overview overview;
    private boolean ended;

    /** What is known about one part. All access is synchronized on the run. */
    private static final class PartState {

        private final Part part;
        private List<Finding> findings = List.of();
        private List<RemovedFinding> removed = List.of();
        private Overview overview;
        private boolean reviewed;
        private boolean checked;
        private ReviewException failure;

        private PartState(Part part) {
            this.part = part;
        }

        private boolean isDone() {
            return reviewed || failure != null;
        }
    }

    /** @param maxCheckLength the most characters for a request that checks findings; 0 turns the check off */
    ReviewRun(BifrostClient client, String instructions, Language language, List<Part> parts, List<String> skills,
              List<RelatedFile> related, int maxCheckLength, Consumer<Progress> progress, Consumer<Review> soFar) {
        this.client = client;
        this.instructions = instructions;
        this.language = language;
        parts.forEach(part -> this.parts.add(new PartState(part)));
        this.skills = skills;
        this.related = related;
        this.maxCheckLength = maxCheckLength;
        this.progress = progress;
        this.soFar = soFar;
    }

    Review run(int parallelRequests, Duration timeLimit, List<Text> warnings) {
        progress.accept(Progress.waitingForModel(0, parts.size()));
        // Works through its tasks in order. A check joins the queue after its review, so behind all waiting reviews.
        ExecutorService executor = Executors.newFixedThreadPool(parallelRequests);
        try {
            List<CompletableFuture<Void>> reviews = parts.stream()
                    .map(state -> CompletableFuture.runAsync(() -> review(state), executor)).toList();
            List<CompletableFuture<Void>> tasks = new ArrayList<>();
            tasks.add(allOf(reviews).thenRunAsync(this::joinSummaries, executor));
            for (int i = 0; i < reviews.size(); i++) {
                PartState state = parts.get(i);
                tasks.add(reviews.get(i).thenRunAsync(() -> check(state), executor));
            }
            allOf(tasks).get(timeLimit.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            log.warn("The model did not finish within {} seconds.", timeLimit.toSeconds());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ReviewException(Text.of("error.stopped"), e);
        } catch (ExecutionException e) {
            throw new IllegalStateException(e.getCause());
        } finally {
            // From here on, requests fail because they are stopped. That must not look like a problem with Bifrost.
            synchronized (this) {
                ended = true;
            }
            executor.shutdownNow();
            client.stop();
        }
        return end(timeLimit, warnings);
    }

    private static CompletableFuture<Void> allOf(List<CompletableFuture<Void>> tasks) {
        return CompletableFuture.allOf(tasks.toArray(CompletableFuture[]::new));
    }

    private void review(PartState state) {
        ModelAnswer.Review answer = null;
        ReviewException failure = null;
        try {
            answer = askForReview(state.part);
        } catch (RuntimeException e) {
            failure = known(e);
        }
        synchronized (this) {
            if (ended) {
                return;
            }
            if (answer != null) {
                state.findings = answer.findings();
                state.overview = answer.overview();
                state.checked = answer.findings().isEmpty() || maxCheckLength == 0;
                state.reviewed = true;
                if (parts.size() == 1) {
                    overview = state.overview;
                }
            }
            state.failure = failure;
            tellUser();
        }
    }

    private ModelAnswer.Review askForReview(Part part) {
        Optional<ModelAnswer.Review> answer =
                ModelAnswer.review(client.ask(instructions, part.text()), part.paths(), skills);
        if (answer.isEmpty()) {
            String reminder = part.text() + "\n\nAnswer only with the JSON object described in your instructions.";
            answer = ModelAnswer.review(client.ask(instructions, reminder), part.paths(), skills);
        }
        return answer.orElseThrow(() -> new ReviewException(Text.of("error.model.form")));
    }

    /**
     * Lets the model look again at its own findings. The request starts exactly like the review request, because
     * many model servers reuse the work for a beginning they have already read.
     */
    private void check(PartState state) {
        List<Finding> findings;
        synchronized (this) {
            if (!state.reviewed || state.checked) {
                return;
            }
            findings = state.findings;
        }
        Map<Integer, String> wrong = Map.of();
        ReviewException failure = null;
        try {
            String question = ReviewPrompt.check(state.part, findings, language);
            if (question.length() > maxCheckLength) {
                throw new ReviewException(Text.of("error.model.findings"));
            }
            wrong = ModelAnswer.wrong(client.ask(instructions, question))
                    .orElseThrow(() -> new ReviewException(Text.of("error.model.form")));
        } catch (RuntimeException e) {
            failure = known(e);
        }
        List<Finding> kept = new ArrayList<>();
        List<RemovedFinding> removed = new ArrayList<>();
        for (int i = 0; i < findings.size(); i++) {
            if (wrong.containsKey(i + 1)) {
                removed.add(new RemovedFinding(findings.get(i), wrong.get(i + 1)));
            } else {
                kept.add(findings.get(i));
            }
        }
        synchronized (this) {
            if (ended) {
                return;
            }
            state.findings = kept;
            state.removed = removed;
            state.checked = failure == null;
            state.failure = failure;
            tellUser();
        }
    }

    /** Joins what the model said about each part. The parts were read apart, so this takes one more short request. */
    private void joinSummaries() {
        List<Overview> summaries;
        synchronized (this) {
            summaries = summaries();
        }
        if (summaries.size() < 2) {
            return;
        }
        try {
            Overview joined = ModelAnswer.overview(
                    client.ask(ReviewPrompt.joinSummaries(language), ReviewPrompt.summaries(summaries)));
            if (joined != null) {
                synchronized (this) {
                    if (ended) {
                        return;
                    }
                    overview = joined.effort() == null ? new Overview(joined.text(), effort(summaries)) : joined;
                    tellUser();
                }
            }
        } catch (ReviewException e) {
            log.warn("The summaries could not be joined: {}", e.getMessage());
        }
    }

    private List<Overview> summaries() {
        return parts.stream().map(state -> state.overview).filter(Objects::nonNull).toList();
    }

    private static Effort effort(List<Overview> summaries) {
        return summaries.stream().map(Overview::effort).filter(Objects::nonNull).max(Comparator.naturalOrder())
                .orElse(null);
    }

    private static ReviewException known(RuntimeException e) {
        return e instanceof ReviewException known ? known
                : new ReviewException(Text.of("error.unexpected"), e);
    }

    private void tellUser() {
        int done = (int) parts.stream().filter(PartState::isDone).count();
        boolean checking = parts.stream().anyMatch(state -> state.reviewed && !state.checked && state.failure == null);
        progress.accept(done == parts.size() && checking ? Progress.checkingFindings()
                : Progress.waitingForModel(done, parts.size()));
        if (parts.stream().anyMatch(state -> state.reviewed)) {
            soFar.accept(result());
        }
    }

    private Review result() {
        Set<Finding> unchecked = new HashSet<>();
        parts.stream().filter(state -> !state.checked && state.failure == null)
                .forEach(state -> unchecked.addAll(state.findings));
        return new Review(parts.stream().flatMap(state -> state.findings.stream()).distinct().toList(), unchecked,
                parts.stream().flatMap(state -> state.removed.stream()).distinct().toList(), overview, related,
                parts.stream().allMatch(state -> state.checked && state.failure == null));
    }

    /** Keeps what succeeded, and warns about the rest. Fails only when no part could be reviewed. */
    private synchronized Review end(Duration timeLimit, List<Text> warnings) {
        ReviewException tooSlow = new ReviewException(Text.of("error.model.slow", timeLimit.toSeconds()));
        for (PartState state : parts) {
            if (state.failure == null && !state.checked) {
                state.failure = tooSlow;
            }
            if (state.failure != null) {
                String files = String.join(", ", new LinkedHashSet<>(state.part.paths()));
                warnings.add(Text.of(state.reviewed ? "warning.not.checked" : "warning.not.reviewed", files)
                        .then(state.failure.text()));
            }
        }
        if (!parts.isEmpty() && parts.stream().noneMatch(state -> state.reviewed)) {
            throw parts.get(0).failure;
        }
        List<Overview> summaries = summaries();
        if (overview == null && !summaries.isEmpty()) {
            overview = new Overview(summaries.stream().limit(MAX_SUMMARIES).map(Overview::text)
                    .collect(Collectors.joining(" ")), effort(summaries));
        }
        return result();
    }
}

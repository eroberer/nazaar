package dev.codereview.bifrost;

import dev.codereview.Language;
import dev.codereview.ReviewException;
import dev.codereview.Text;
import dev.codereview.bifrost.BifrostReviewer.Review;
import dev.codereview.bifrost.ReviewPrompt.Part;
import dev.codereview.pullrequest.PullRequest;
import dev.codereview.pullrequest.PullRequest.ChangedFile;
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
import java.util.LinkedHashMap;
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
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The requests to the model for one review. All parts are reviewed first with little text, so that the user sees
 * findings as early as possible. Only where it is needed does the model take a second look: at its own findings, at the
 * files it asked for, and at those that use something that is gone or declared differently.
 */
final class ReviewRun {

    private static final Logger log = LoggerFactory.getLogger(ReviewRun.class);
    private static final int MAX_SUMMARIES = 3;

    private final BifrostClient client;
    private final String instructions;
    private final Language language;
    private final List<PartState> parts = new ArrayList<>();
    private final List<String> skills;
    private final Map<String, RelatedFile> related = new LinkedHashMap<>();
    private final Map<String, ChangedFile> changed = new LinkedHashMap<>();
    private final Set<String> opened = new HashSet<>();
    private final boolean checkFindings;
    private final int maxOpenLength;
    private final int maxQuestionLength;
    private final Consumer<Progress> progress;
    private final Consumer<Review> soFar;
    private Overview overview;
    private boolean ended;

    /** What is known about one part. All access is synchronized on the run. */
    private static final class PartState {

        private final Part part;
        private List<Finding> findings = List.of();
        private List<RemovedFinding> removed = List.of();
        private List<String> lookAt = List.of();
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

    /**
     * @param maxOpenLength     the most characters of files to open for a second look
     * @param maxQuestionLength the most characters of a request, without the instructions
     */
    ReviewRun(BifrostClient client, String instructions, Language language, List<Part> parts, List<String> skills,
              PullRequest pullRequest, boolean checkFindings, int maxOpenLength, int maxQuestionLength,
              Consumer<Progress> progress, Consumer<Review> soFar) {
        this.client = client;
        this.instructions = instructions;
        this.language = language;
        parts.forEach(part -> this.parts.add(new PartState(part)));
        this.skills = skills;
        pullRequest.related().forEach(file -> related.put(file.path(), file));
        pullRequest.files().stream().filter(file -> file.content() != null)
                .forEach(file -> changed.put(file.path(), file));
        this.checkFindings = checkFindings;
        this.maxOpenLength = maxOpenLength;
        this.maxQuestionLength = maxQuestionLength;
        this.progress = progress;
        this.soFar = soFar;
    }

    Review run(int parallelRequests, Duration timeLimit, List<Text> warnings) {
        progress.accept(Progress.waitingForModel(0, parts.size()));
        // Works through its tasks in order. A second look joins the queue after its review, so behind all waiting reviews.
        ExecutorService executor = Executors.newFixedThreadPool(parallelRequests);
        try {
            List<CompletableFuture<Void>> reviews = parts.stream()
                    .map(state -> CompletableFuture.runAsync(() -> review(state), executor)).toList();
            List<CompletableFuture<Void>> tasks = new ArrayList<>();
            tasks.add(allOf(reviews).thenRunAsync(this::joinSummaries, executor));
            for (int i = 0; i < reviews.size(); i++) {
                PartState state = parts.get(i);
                tasks.add(reviews.get(i).thenRunAsync(() -> lookAgain(state), executor));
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
                state.lookAt = filesToOpen(state.part, answer.lookAt());
                state.checked = state.lookAt.isEmpty() && (answer.findings().isEmpty() || !checkFindings);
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
        List<String> known = Stream.concat(related.keySet().stream(), changed.keySet().stream()).toList();
        Optional<ModelAnswer.Review> answer =
                ModelAnswer.review(client.ask(instructions, part.text()), part.paths(), known, skills);
        if (answer.isEmpty()) {
            String reminder = part.text() + "\n\nAnswer only with the JSON object described in your instructions.";
            answer = ModelAnswer.review(client.ask(instructions, reminder), part.paths(), known, skills);
        }
        return answer.orElseThrow(() -> new ReviewException(Text.of("error.model.form")));
    }

    /** The files that the model asked for, and those that surely do not fit the change, even when it did not ask. */
    private List<String> filesToOpen(Part part, List<String> asked) {
        return Stream.concat(asked.stream(), related.values().stream()
                .filter(file -> file.atRisk() && ReviewPrompt.belongs(file, part)).map(RelatedFile::path))
                .distinct().toList();
    }

    /** Lets the model check its own findings and read the files it needs, with only the changes that matter for that. */
    private void lookAgain(PartState state) {
        List<Finding> findings;
        List<String> lookAt;
        synchronized (this) {
            if (!state.reviewed || state.checked) {
                return;
            }
            findings = state.findings;
            lookAt = state.lookAt;
        }
        ModelAnswer.SecondLook answer = new ModelAnswer.SecondLook(Map.of(), List.of());
        Set<String> fitted = new HashSet<>();
        ReviewException failure = null;
        try {
            List<Finding> toCheck = checkFindings ? findings : List.of();
            String question = question(state.part, toCheck, lookAt, fitted);
            if (question.length() > maxQuestionLength) {
                throw new ReviewException(Text.of("error.model.findings"));
            }
            if (!toCheck.isEmpty() || !fitted.isEmpty()) {
                answer = ModelAnswer.secondLook(client.ask(instructions, question), !toCheck.isEmpty(),
                        state.part.paths(), skills).orElseThrow(() -> new ReviewException(Text.of("error.model.form")));
            }
        } catch (RuntimeException e) {
            failure = known(e);
        }
        List<Finding> kept = new ArrayList<>();
        List<RemovedFinding> removed = new ArrayList<>();
        for (int i = 0; i < findings.size(); i++) {
            if (answer.wrong().containsKey(i + 1)) {
                removed.add(new RemovedFinding(findings.get(i), answer.wrong().get(i + 1)));
            } else {
                kept.add(findings.get(i));
            }
        }
        // Some models repeat what they already reported, also what they just called wrong.
        answer.findings().stream().filter(found -> findings.stream().noneMatch(known -> isSame(known, found)))
                .forEach(kept::add);
        synchronized (this) {
            if (ended) {
                return;
            }
            state.findings = kept;
            state.removed = removed;
            state.checked = failure == null;
            state.failure = failure;
            if (failure == null) {
                opened.addAll(fitted);
            }
            tellUser();
        }
    }

    private String question(Part part, List<Finding> findings, List<String> lookAt, Set<String> fitted) {
        Set<String> about = new HashSet<>();
        findings.forEach(finding -> about.add(finding.file()));
        Map<String, String> open = new LinkedHashMap<>();
        for (String path : lookAt) {
            RelatedFile file = related.get(path);
            if (file == null) {
                about.add(path);
                open.put(path, ReviewPrompt.opened(changed.get(path)));
            } else {
                about.addAll(file.changedPaths());
                open.put(path, ReviewPrompt.opened(file));
            }
        }
        return ReviewPrompt.secondLook(part, findings, open, about, language, maxOpenLength, maxQuestionLength, fitted);
    }

    private static boolean isSame(Finding one, Finding other) {
        return one.file().equals(other.file())
                && (one.line() > 0 && one.line() == other.line() && one.category() == other.category()
                || one.comment().equalsIgnoreCase(other.comment()));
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
        parts.stream().filter(state -> checkFindings && !state.checked && state.failure == null)
                .forEach(state -> unchecked.addAll(state.findings));
        return new Review(parts.stream().flatMap(state -> state.findings.stream()).distinct().toList(), unchecked,
                parts.stream().flatMap(state -> state.removed.stream()).distinct().toList(), overview,
                related.values().stream().filter(file -> opened.contains(file.path())).toList(),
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

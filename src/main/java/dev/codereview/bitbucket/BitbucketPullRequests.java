package dev.codereview.bitbucket;

import dev.codereview.ConnectionSettings;
import dev.codereview.ReviewException;
import dev.codereview.Text;
import dev.codereview.bitbucket.BitbucketAnswers.DiffAnswer;
import dev.codereview.bitbucket.BitbucketAnswers.FileDiff;
import dev.codereview.bitbucket.BitbucketAnswers.FilePage;
import dev.codereview.bitbucket.BitbucketAnswers.Hunk;
import dev.codereview.bitbucket.BitbucketAnswers.PullRequestAnswer;
import dev.codereview.bitbucket.BitbucketAnswers.PullRequestPage;
import dev.codereview.bitbucket.BitbucketAnswers.Ref;
import dev.codereview.bitbucket.BitbucketAnswers.Repository;
import dev.codereview.bitbucket.BitbucketAnswers.Segment;
import dev.codereview.bitbucket.BitbucketClient.Sources;
import dev.codereview.bitbucket.RepositoryCache.Copy;
import dev.codereview.pullrequest.OpenPullRequest;
import dev.codereview.pullrequest.OpenPullRequests;
import dev.codereview.pullrequest.PullRequest;
import dev.codereview.pullrequest.PullRequest.Change;
import dev.codereview.pullrequest.PullRequest.ChangedFile;
import dev.codereview.pullrequest.PullRequest.ProjectSkill;
import dev.codereview.pullrequest.PullRequest.RelatedFile;
import dev.codereview.pullrequest.PullRequestRef;
import dev.codereview.related.RelatedFinder;
import dev.codereview.review.Progress;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Reads pull requests from a self-hosted Bitbucket server. It only reads and never changes anything there. */
@Component
public class BitbucketPullRequests {

    private static final Logger log = LoggerFactory.getLogger(BitbucketPullRequests.class);
    private static final int MAX_FILE_CONTENTS = 100;
    private static final int FILES_PER_PAGE = 1000;
    private static final int MAX_FILE_PAGES = 50;
    private static final int LISTED_PER_PAGE = 10;
    private static final int READ_PER_PAGE = 100;
    private static final int MAX_READ_PAGES = 20;
    private static final Duration LISTED_AGE = Duration.ofDays(7);
    private static final int PARALLEL_REQUESTS = 8;
    private static final Duration MAX_WAIT = Duration.ofMinutes(3);
    private static final Text TOO_MANY_FILES = Text.of("warning.files.many", MAX_FILE_CONTENTS);

    private final SkippedFiles skippedFiles;
    private final RepositoryCache cache;
    private final GitRepositories git;

    BitbucketPullRequests(SkippedFiles skippedFiles, RepositoryCache cache, GitRepositories git) {
        this.skippedFiles = skippedFiles;
        this.cache = cache;
        this.git = git;
    }

    /** A pull request that Bitbucket has shown to the user, so the user may read it. */
    public static final class Found {

        private final PullRequestRef ref;
        private final PullRequestAnswer answer;
        private final BitbucketClient client;

        private Found(PullRequestRef ref, PullRequestAnswer answer, BitbucketClient client) {
            this.ref = ref;
            this.answer = answer;
            this.client = client;
        }

        /** The newest commit of the pull request. */
        public String commit() {
            return answer.fromRef().latestCommit();
        }
    }

    public Found find(PullRequestRef ref, ConnectionSettings settings) {
        String server = PullRequestRef.normalizeServer(settings.bitbucketUrl());
        if (!ref.server().equals(server)) {
            throw new ReviewException(Text.of("error.link.server", server));
        }
        BitbucketClient client = new BitbucketClient(server, settings);
        PullRequestAnswer answer = client.getJson(client.repository(ref.projectKey(), ref.repository(),
                "pull-requests", Long.toString(ref.id())), PullRequestAnswer.class);
        if (answer.fromRef() == null || answer.toRef() == null) {
            throw new ReviewException(Text.of("error.bitbucket.other"));
        }
        return new Found(ref, answer, client);
    }

    public PullRequest load(Found found, ConnectionSettings settings, Consumer<Progress> progress) {
        PullRequestRef ref = found.ref;
        PullRequestAnswer answer = found.answer;
        BitbucketClient client = found.client;
        List<Text> warnings = new ArrayList<>();
        progress.accept(Progress.reading(answer.title()));
        String target = answer.toRef().latestCommit();
        RepositoryCache.Key key = new RepositoryCache.Key(ref.server(), ref.projectKey(), ref.repository(), target);
        String branch = answer.toRef().id() == null ? "refs/heads/" + answer.toRef().displayId() : answer.toRef().id();
        AtomicBoolean startedHere = new AtomicBoolean();
        Supplier<Copy> reader = () -> {
            startedHere.set(true);
            return read(client, ref, key, branch, settings.bitbucketToken());
        };
        // Starts first, because this can be the slowest step.
        CompletableFuture<Copy> repository = cache.get(key, reader);

        ExecutorService executor = Executors.newFixedThreadPool(PARALLEL_REQUESTS);
        try {
            DiffAnswer diff = client.getJson(
                    client.repository(ref.projectKey(), ref.repository(), "pull-requests",
                                    Long.toString(ref.id()), "diff")
                            .queryParam("contextLines", 10).queryParam("withComments", false), DiffAnswer.class);
            List<String> skipped = new ArrayList<>();
            List<ChangedFile> files = files(client, answer.fromRef(), diff, executor, skipped, warnings);
            progress.accept(!repository.isDone() && git.isNew(key) ? Progress.downloading() : Progress.findingRelated());
            Copy copy = copyOrNull(repository, startedHere, () -> cache.get(key, reader), warnings);
            // Only a complete copy surely holds all skills.
            List<ProjectSkill> skills = copy != null && copy.complete() ? copy.skills()
                    : skills(client, ref, target, warnings);
            if (copy != null && copy.complete()) {
                warnings.addAll(copy.skillWarnings());
            }
            List<RelatedFile> related = copy == null ? List.of() : RelatedFinder.find(files, copy.sources());
            String description = answer.description() == null ? "" : answer.description();
            return new PullRequest(ref, answer.title(), description, answer.authorName(),
                    answer.fromRef().displayId(), answer.toRef().displayId(), files, skipped, skills, related,
                    warnings, copy != null);
        } finally {
            executor.shutdownNow();
        }
    }

    /** Reads the target branch with git, or as a zip file when git cannot be used. */
    private Copy read(BitbucketClient client, PullRequestRef ref, RepositoryCache.Key key, String branch, String token) {
        Predicate<String> wanted = path -> RelatedFinder.isSource(path) || isSkill(path);
        Sources sources = null;
        if (git.canRead(key)) {
            try {
                sources = git.read(key, branch, token, wanted);
            } catch (IOException e) {
                log.warn("Git could not be used, so the repository is read as a zip file: {}", e.getMessage());
            }
        }
        if (sources == null) {
            sources = client.getSources(client.repository(ref.projectKey(), ref.repository(), "archive")
                    .queryParam("at", key.commit()).queryParam("format", "zip"), wanted);
        }
        List<ProjectSkill> skills = new ArrayList<>();
        List<Text> warnings = new ArrayList<>();
        Map<String, String> code = new HashMap<>();
        new TreeMap<>(sources.files()).forEach((path, text) -> {
            if (isSkill(path)) {
                addSkill(path, text, ref, skills, warnings);
            } else if (text != null) {
                code.put(path, text);
            }
        });
        return new Copy(skills, warnings, code, sources.complete());
    }

    /** Waits for the repository. Without it, a review is still possible. */
    private static Copy copyOrNull(CompletableFuture<Copy> repository, AtomicBoolean startedHere,
                                   Supplier<CompletableFuture<Copy>> again, List<Text> warnings) {
        Text reason;
        try {
            Copy copy = result(repository);
            if (!copy.complete()) {
                warnings.add(Text.of("warning.repository.large"));
            }
            return copy;
        } catch (TimeoutException e) {
            reason = Text.of("warning.related.downloading");
        } catch (ReviewException e) {
            if (!Thread.currentThread().isInterrupted() && !startedHere.get()) {
                // It failed for another user, whose token may be the reason.
                startedHere.set(true);
                return copyOrNull(again.get(), startedHere, again, warnings);
            }
            log.warn("Could not read the repository for related files: {}", e.getMessage(), e.getCause());
            reason = e.text();
        }
        warnings.add(Text.of("warning.related").then(reason));
        return null;
    }

    private static <T> T result(Future<T> task) throws TimeoutException {
        try {
            return task.get(MAX_WAIT.toSeconds(), TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof ReviewException known ? known : new IllegalStateException(e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ReviewException(Text.of("error.stopped"), e);
        }
    }

    /**
     * Finds the open pull requests that involve the owner of the token and were opened or updated in the last week, the
     * latest change first, ten at a time.
     *
     * @param start how many of them to skip
     */
    public OpenPullRequests listOpen(int start, ConnectionSettings settings) {
        String server = PullRequestRef.normalizeServer(settings.bitbucketUrl());
        BitbucketClient client = new BitbucketClient(server, settings);
        long oldest = Instant.now().minus(LISTED_AGE).toEpochMilli();
        List<PullRequestAnswer> recent = new ArrayList<>();
        Integer next = 0;
        // Reads all pages, because an old pull request that changed today can be on the last one.
        for (int pages = 0; next != null && pages < MAX_READ_PAGES; pages++) {
            PullRequestPage page = client.getJson(client.openPullRequests()
                    .queryParam("order", "NEWEST").queryParam("start", next).queryParam("limit", READ_PER_PAGE),
                    PullRequestPage.class);
            if (page.values() == null) {
                throw new ReviewException(Text.of("error.bitbucket.other"));
            }
            page.values().stream().filter(answer -> answer.lastChange() >= oldest).forEach(recent::add);
            next = page.isLastPage() ? null : page.nextPageStart();
        }
        List<OpenPullRequest> open = recent.stream()
                .sorted(Comparator.comparingLong(PullRequestAnswer::lastChange).reversed())
                .skip(Math.max(0, start)).limit(LISTED_PER_PAGE).map(answer -> listed(server, answer)).toList();
        int end = Math.max(0, start) + open.size();
        return new OpenPullRequests(open, end < recent.size() && !open.isEmpty() ? end : null);
    }

    private static OpenPullRequest listed(String server, PullRequestAnswer answer) {
        Repository target = answer.toRef().repository();
        return new OpenPullRequest(new PullRequestRef(server, target.project().key(), target.slug(), answer.id()),
                answer.title(), answer.authorName(), Instant.ofEpochMilli(answer.lastChange()),
                answer.fromRef() == null ? null : answer.fromRef().latestCommit());
    }

    private List<ChangedFile> files(BitbucketClient client, Ref source, DiffAnswer answer, ExecutorService executor,
                                    List<String> skipped, List<Text> warnings) {
        if (answer.truncated()) {
            warnings.add(Text.of("warning.changes.left"));
        }
        List<FileDiff> diffs = new ArrayList<>();
        Map<String, Future<String>> contents = new HashMap<>();
        for (FileDiff file : answer.diffs() == null ? List.<FileDiff>of() : answer.diffs()) {
            String path = path(file);
            if (skippedFiles.contains(path)) {
                skipped.add(path);
                continue;
            }
            diffs.add(file);
            // The changes already hold all of a new file, and nothing is left of a deleted one.
            Change change = change(file);
            if (change != Change.ADDED && change != Change.DELETED && !hunks(file).isEmpty()) {
                if (contents.size() < MAX_FILE_CONTENTS) {
                    contents.put(path, executor.submit(() -> content(client, source, path)));
                } else if (!warnings.contains(TOO_MANY_FILES)) {
                    warnings.add(TOO_MANY_FILES);
                }
            }
        }
        List<ChangedFile> files = new ArrayList<>();
        for (FileDiff file : diffs) {
            String path = path(file);
            Change change = change(file);
            String diff = unified(file);
            if (isTruncated(file)) {
                warnings.add(Text.of("warning.changes.short", path));
            }
            String content = change == Change.ADDED && !diff.isEmpty() ? addedLines(diff) : null;
            if (contents.containsKey(path)) {
                try {
                    content = result(contents.get(path));
                } catch (TimeoutException e) {
                    log.warn("Reading {} took too long.", path);
                }
                if (content == null) {
                    warnings.add(Text.of("warning.file", path));
                }
            }
            String previousPath = file.source() == null ? path : file.source().value();
            files.add(new ChangedFile(path, previousPath, change, diff, content));
        }
        return files;
    }

    private static String path(FileDiff file) {
        return (file.destination() == null ? file.source() : file.destination()).value();
    }

    private static String addedLines(String diff) {
        return diff.lines().filter(line -> line.startsWith("+")).map(line -> line.substring(1) + "\n")
                .collect(Collectors.joining());
    }

    private static Change change(FileDiff file) {
        if (file.source() == null) {
            return Change.ADDED;
        }
        if (file.destination() == null) {
            return Change.DELETED;
        }
        return file.source().equals(file.destination()) ? Change.CHANGED : Change.MOVED;
    }

    private static boolean isTruncated(FileDiff file) {
        return file.truncated() || hunks(file).stream()
                .anyMatch(hunk -> hunk.truncated() || hunk.segments().stream().anyMatch(Segment::truncated));
    }

    private static List<Hunk> hunks(FileDiff file) {
        return file.hunks() == null ? List.of() : file.hunks();
    }

    private static String unified(FileDiff file) {
        StringBuilder text = new StringBuilder();
        for (Hunk hunk : hunks(file)) {
            text.append("@@ -%d,%d +%d,%d @@\n".formatted(hunk.sourceLine(), hunk.sourceSpan(),
                    hunk.destinationLine(), hunk.destinationSpan()));
            for (Segment segment : hunk.segments()) {
                char marker = switch (segment.type()) {
                    case "ADDED" -> '+';
                    case "REMOVED" -> '-';
                    default -> ' ';
                };
                segment.lines().forEach(line -> text.append(marker).append(line.line()).append('\n'));
            }
        }
        return text.toString();
    }

    private static String content(BitbucketClient client, Ref ref, String path) {
        return text(client, ref.repository().project().key(), ref.repository().slug(), path, ref.latestCommit());
    }

    private static String text(BitbucketClient client, String projectKey, String repository, String path,
                               String commit) {
        return client.getText(client.repository(projectKey, repository, "raw")
                .pathSegment(path.split("/")).queryParam("at", commit));
    }

    /** Reads skills from the target branch, so that a pull request cannot change the rules it is reviewed by. */
    private static List<ProjectSkill> skills(BitbucketClient client, PullRequestRef ref, String commit,
                                             List<Text> warnings) {
        List<ProjectSkill> skills = new ArrayList<>();
        Integer start = 0;
        for (int page = 0; start != null; page++) {
            if (page == MAX_FILE_PAGES) {
                warnings.add(Text.of("warning.skills.many"));
                break;
            }
            FilePage files = client.getJson(client.repository(ref.projectKey(), ref.repository(), "files")
                    .queryParam("at", commit).queryParam("start", start).queryParam("limit", FILES_PER_PAGE),
                    FilePage.class);
            for (String path : files.values()) {
                if (isSkill(path)) {
                    addSkill(path, text(client, ref.projectKey(), ref.repository(), path, commit), ref, skills,
                            warnings);
                }
            }
            start = files.isLastPage() ? null : files.nextPageStart();
        }
        return skills;
    }

    private static boolean isSkill(String path) {
        return path.equals("SKILL.md") || path.endsWith("/SKILL.md");
    }

    private static void addSkill(String path, String content, PullRequestRef ref, List<ProjectSkill> skills,
                                 List<Text> warnings) {
        if (content == null) {
            warnings.add(Text.of("warning.skill", path));
        } else {
            skills.add(new ProjectSkill(skillName(path, ref.repository()), content));
        }
    }

    /** A skill is named after its folder, or after the repository when it is at the top level. */
    private static String skillName(String path, String repository) {
        String[] parts = path.split("/");
        return parts.length == 1 ? repository : parts[parts.length - 2];
    }
}

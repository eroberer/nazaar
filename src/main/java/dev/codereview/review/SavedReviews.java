package dev.codereview.review;

import dev.codereview.Language;
import dev.codereview.SafeName;
import dev.codereview.Text;
import dev.codereview.pullrequest.PullRequestRef;
import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Keeps the last finished review of each pull request on this computer. Ask for one only after Bitbucket has shown
 * the pull request to the user, because a review contains code and this class does not know who may read it.
 * There is one review for each language, because the model wrote it in that language.
 */
@Component
public class SavedReviews {

    private static final Logger log = LoggerFactory.getLogger(SavedReviews.class);
    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{40,64}");
    private static final Pattern FILE = Pattern.compile("[0-9a-f]{16}-[0-9a-f]{40,64}-(tr|en)\\.json");

    /** What the list of pull requests says about an earlier review. */
    public enum Mark {
        REVIEWED, REVIEWED_IN_OTHER_LANGUAGE, NEW_COMMITS;

        public Text label() {
            return Text.of(this == NEW_COMMITS ? "mark.outdated" : "mark.reviewed");
        }
    }

    private final JsonMapper json = JsonMapper.builder().build();
    private final Path folder;
    private final Duration keep;

    SavedReviews(@Value("${app.reviews.folder}") String folder, @Value("${app.reviews.keep}") Duration keep) {
        this.folder = folder.isBlank() ? null : Path.of(folder.strip());
        this.keep = keep;
    }

    /** Returns null when the pull request was not reviewed. */
    public Mark mark(PullRequestRef ref, String commit, Language language) {
        List<Path> files = files(ref);
        if (files.isEmpty()) {
            return null;
        }
        if (files.contains(file(ref, commit, language))) {
            return Mark.REVIEWED;
        }
        return files.stream().anyMatch(file -> isFor(file, commit)) ? Mark.REVIEWED_IN_OTHER_LANGUAGE : Mark.NEW_COMMITS;
    }

    Optional<ReviewResult> find(PullRequestRef ref, String commit, Language language) {
        Path file = file(ref, commit, language);
        if (folder == null || !Files.exists(file)) {
            return Optional.empty();
        }
        try {
            return Optional.of(json.readValue(Files.readAllBytes(file), ReviewResult.class));
        } catch (IOException | JacksonException e) {
            log.warn("A saved review could not be read, so the pull request is reviewed again.", e);
            return Optional.empty();
        }
    }

    /** Replaces the earlier review in this language, and all reviews of earlier commits. */
    void save(PullRequestRef ref, String commit, Language language, ReviewResult result) {
        if (folder == null || commit == null || !COMMIT.matcher(commit).matches()) {
            return;
        }
        try {
            Files.createDirectories(folder);
            Path file = file(ref, commit, language);
            // Written aside first, so that nobody reads half a file.
            Path unfinished = Files.createTempFile(folder, "unfinished", ".tmp");
            Files.write(unfinished, json.writeValueAsBytes(result));
            Files.move(unfinished, file, StandardCopyOption.REPLACE_EXISTING);
            for (Path other : files(ref)) {
                if (!isFor(other, commit)) {
                    Files.deleteIfExists(other);
                }
            }
            deleteOld();
        } catch (IOException | JacksonException e) {
            log.warn("The review could not be saved.", e);
        }
    }

    private Path file(PullRequestRef ref, String commit, Language language) {
        return folder == null ? null : folder.resolve(prefix(ref) + commit + "-" + language.code() + ".json");
    }

    private static boolean isFor(Path file, String commit) {
        return file.getFileName().toString().contains("-" + commit + "-");
    }

    private static String prefix(PullRequestRef ref) {
        return SafeName.of(ref.url()) + "-";
    }

    private List<Path> files(PullRequestRef ref) {
        String prefix = prefix(ref);
        return own().filter(file -> file.getFileName().toString().startsWith(prefix)).toList();
    }

    private Stream<Path> own() {
        if (folder == null || !Files.isDirectory(folder)) {
            return Stream.empty();
        }
        try (Stream<Path> files = Files.list(folder)) {
            return files.filter(file -> FILE.matcher(file.getFileName().toString()).matches()).toList().stream();
        } catch (IOException e) {
            log.warn("The saved reviews could not be listed.", e);
            return Stream.empty();
        }
    }

    /** Deletes only files that this app made. */
    @PostConstruct
    void deleteOld() {
        FileTime oldest = FileTime.from(Instant.now().minus(keep));
        own().forEach(file -> {
            try {
                if (Files.getLastModifiedTime(file).compareTo(oldest) < 0) {
                    Files.deleteIfExists(file);
                }
            } catch (IOException e) {
                log.warn("An old review could not be deleted.", e);
            }
        });
    }
}

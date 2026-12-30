package dev.codereview.review;

import static org.assertj.core.api.Assertions.assertThat;

import dev.codereview.Language;
import dev.codereview.Text;
import dev.codereview.pullrequest.PullRequest;
import dev.codereview.pullrequest.PullRequest.ProjectSkill;
import dev.codereview.pullrequest.PullRequest.RelatedFile;
import dev.codereview.pullrequest.PullRequestRef;
import dev.codereview.pullrequest.SamplePullRequest;
import dev.codereview.review.SavedReviews.Mark;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SavedReviewsTest {

    private static final PullRequestRef REF =
            PullRequestRef.parse("https://git.example.com/projects/SHOP/repos/orders/pull-requests/7");
    private static final PullRequestRef OTHER =
            PullRequestRef.parse("https://git.example.com/projects/SHOP/repos/orders/pull-requests/8");
    private static final String FIRST = "a".repeat(40);
    private static final String SECOND = "b".repeat(40);
    private static final Instant TIME = Instant.parse("2026-12-29T10:15:30Z");

    @TempDir
    private Path folder;
    private SavedReviews reviews;

    @BeforeEach
    void start() {
        reviews = reviews(folder.toString());
    }

    @Test
    void bringsAReviewBackAfterARestart() {
        reviews.save(REF, FIRST, Language.TURKISH, result());

        ReviewResult found = reviews(folder.toString()).find(REF, FIRST, Language.TURKISH).orElseThrow();

        assertThat(found).isEqualTo(result());
        assertThat(found.saved()).isEqualTo(new ReviewResult.Saved("company/model", TIME));
        assertThat(found.pullRequest().files().get(0).diff()).isNotEmpty();
        assertThat(found.pullRequest().files().get(0).content()).as("the page does not need it").isNull();
        assertThat(found.related().get(0).text()).isEmpty();
    }

    @Test
    void marksReviewedAndChangedPullRequests() {
        reviews.save(REF, FIRST, Language.TURKISH, result());

        assertThat(reviews.mark(REF, FIRST, Language.TURKISH)).isEqualTo(Mark.REVIEWED);
        assertThat(reviews.mark(REF, SECOND, Language.TURKISH)).isEqualTo(Mark.NEW_COMMITS);
        assertThat(reviews.mark(OTHER, FIRST, Language.TURKISH)).isNull();
        assertThat(reviews.find(REF, SECOND, Language.TURKISH)).isEmpty();
    }

    @Test
    void keepsOneReviewForEachLanguage() {
        reviews.save(REF, FIRST, Language.TURKISH, result());

        assertThat(reviews.find(REF, FIRST, Language.ENGLISH)).isEmpty();
        assertThat(reviews.mark(REF, FIRST, Language.ENGLISH)).isEqualTo(Mark.REVIEWED_IN_OTHER_LANGUAGE);

        reviews.save(REF, FIRST, Language.ENGLISH, result());

        assertThat(reviews.mark(REF, FIRST, Language.ENGLISH)).isEqualTo(Mark.REVIEWED);
        assertThat(reviews.mark(REF, FIRST, Language.TURKISH)).isEqualTo(Mark.REVIEWED);
    }

    @Test
    void keepsOnlyTheLastReviewOfAPullRequest() throws IOException {
        reviews.save(REF, FIRST, Language.TURKISH, result());
        reviews.save(REF, SECOND, Language.TURKISH, result());

        assertThat(reviews.find(REF, FIRST, Language.TURKISH)).isEmpty();
        try (Stream<Path> files = Files.list(folder)) {
            assertThat(files).hasSize(1);
        }
    }

    @Test
    void deletesOnlyItsOwnOldFiles() throws IOException {
        reviews.save(REF, FIRST, Language.TURKISH, result());
        Path other = Files.writeString(folder.resolve("notes.json"), "mine");
        try (Stream<Path> files = Files.list(folder)) {
            for (Path file : files.toList()) {
                Files.setLastModifiedTime(file, FileTime.from(Instant.now().minus(Duration.ofDays(91))));
            }
        }

        reviews.deleteOld();

        assertThat(reviews.mark(REF, FIRST, Language.TURKISH)).isNull();
        assertThat(other).exists();
    }

    @Test
    void opensAReviewFromBeforeFindingsSaidWhatToDo() throws IOException {
        reviews.save(REF, FIRST, Language.TURKISH, result());
        try (Stream<Path> files = Files.list(folder)) {
            Path file = files.findFirst().orElseThrow();
            Files.writeString(file, Files.readString(file).replaceAll("\"action\":\"[^\"]*\",", ""));
            assertThat(Files.readString(file)).doesNotContain("action");
        }

        assertThat(reviews.find(REF, FIRST, Language.TURKISH).orElseThrow().findings())
                .hasSize(5).allMatch(finding -> finding.action() == null);
    }

    @Test
    void ignoresADamagedFileAndAFolderThatIsSwitchedOff() throws IOException {
        reviews.save(REF, FIRST, Language.TURKISH, result());
        try (Stream<Path> files = Files.list(folder)) {
            Files.writeString(files.findFirst().orElseThrow(), "{");
        }
        assertThat(reviews.find(REF, FIRST, Language.TURKISH)).isEmpty();

        SavedReviews off = reviews("");
        off.save(REF, FIRST, Language.TURKISH, result());
        assertThat(off.find(REF, FIRST, Language.TURKISH)).isEmpty();
        assertThat(off.mark(REF, FIRST, Language.TURKISH)).isNull();
    }

    private static SavedReviews reviews(String folder) {
        return new SavedReviews(folder, Duration.ofDays(90));
    }

    private static ReviewResult result() {
        PullRequest pullRequest = SamplePullRequest.create(REF);
        Finding finding = SampleFindings.create(Locale.ENGLISH).get(0);
        return new ReviewResult(pullRequest, List.of(new ProjectSkill("logging", "rules")),
                List.of(new RelatedFile("A.java", Text.of("related.uses", "B"), "class A {}", Set.of("B.java"), List.of("line 1: b()"), true)),
                SampleFindings.create(Locale.ENGLISH), Set.of(), List.of(new RemovedFinding(finding, null)), SampleFindings.overview(Locale.ENGLISH),
                new ReviewTime(Duration.ofMillis(1500), Duration.ofSeconds(20)), false, true, List.of(Text.of("warning.related").then(Text.of("error.stopped"))), false,
                null).toSave("company/model", TIME);
    }
}

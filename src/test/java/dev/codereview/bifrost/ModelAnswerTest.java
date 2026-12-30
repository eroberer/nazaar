package dev.codereview.bifrost;

import static org.assertj.core.api.Assertions.assertThat;

import dev.codereview.review.Category;
import dev.codereview.review.Finding;
import dev.codereview.review.Overview;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ModelAnswerTest {

    private static final List<String> PATHS = List.of("src/A.java", "src/B.java", "test/B.java");

    @Test
    void readsJsonInsideACodeBlockAfterThinking() {
        assertThat(read("""
                <think>Is {this} a problem?</think>
                Here you go:
                ```json
                {"findings": [{"category": "REGRESSION", "file": "src/A.java", "line": 4, "comment": "Check removed.",
                  "details": null, "action": "Put it back.", "code": "a();", "suggestion": "null", "skill": "logging"}]}
                ```""")).containsExactly(
                new Finding(Category.REGRESSION, "src/A.java", 4, "Check removed.", null, "Put it back.", "a();", null, "logging"));
    }

    @Test
    void movesALongCommentIntoTheDetails() {
        String rest = "It goes on and on. ".repeat(10).strip();
        Finding finding = read(finding("\"file\": \"src/A.java\", \"comment\": \"Short start. " + rest + "\"")).get(0);

        assertThat(finding.comment()).isEqualTo("Short start.");
        assertThat(finding.details()).isEqualTo("Short start. " + rest);
    }

    @Test
    void cutsALongSentenceBetweenWords() {
        Finding finding = read(finding("\"file\": \"src/A.java\", \"comment\": \"" + "word ".repeat(60) + "\"")).get(0);

        assertThat(finding.comment()).hasSizeLessThanOrEqualTo(121).endsWith("word…");
    }

    @Test
    void acceptsAFileNameOnlyWhenItIsClear() {
        assertThat(read(finding("\"file\": \"A.java\", \"comment\": \"x\"")).get(0).file()).isEqualTo("src/A.java");
        assertThat(read(finding("\"file\": \"B.java\", \"comment\": \"x\""))).isEmpty();
        assertThat(read(finding("\"file\": \"Made/Up.java\", \"comment\": \"x\""))).isEmpty();
    }

    @Test
    void leavesOutAnUnknownSkillAndAMissingLine() {
        Finding finding = read(finding("\"file\": \"src/A.java\", \"comment\": \"x\", \"skill\": \"made-up\"")).get(0);

        assertThat(finding.skill()).isNull();
        assertThat(finding.line()).isZero();
        assertThat(finding.category()).isEqualTo(Category.BEST_PRACTICE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Looks good to me!", "{\"findings\": [{\"file\": ", "{\"result\": []}"})
    void reportsAnswersItCannotRead(String answer) {
        assertThat(ModelAnswer.review(answer, PATHS, PATHS, List.of())).isEmpty();
    }

    @Test
    void readsWhichFindingsAreWrong() {
        assertThat(ModelAnswer.secondLook("{\"wrong\": [{\"number\": 2, \"reason\": \"No.\"}, 3]}", true, PATHS, List.of()).orElseThrow().wrong())
                .containsOnlyKeys(2, 3).containsEntry(2, "No.").containsEntry(3, null);
        assertThat(ModelAnswer.secondLook("{\"wrong\": []}", true, PATHS, List.of()).orElseThrow().wrong()).isEmpty();
        assertThat(ModelAnswer.secondLook("All right.", true, PATHS, List.of())).isEmpty();
    }

    @Test
    void keepsTheSummaryShort() {
        assertThat(ModelAnswer.overview("{\"summary\": \"" + "word ".repeat(200) + "\", \"effort\": \"medium\"}"))
                .satisfies(overview -> assertThat(overview.text()).hasSizeLessThanOrEqualTo(401).endsWith("word…"))
                .extracting(Overview::effort).isEqualTo(Overview.Effort.MEDIUM);
        assertThat(ModelAnswer.overview("{}")).isNull();
    }

    private static String finding(String fields) {
        return "{\"findings\": [{" + fields + "}]}";
    }

    private static List<Finding> read(String answer) {
        return ModelAnswer.review(answer, PATHS, PATHS, List.of("logging")).orElseThrow().findings();
    }
}

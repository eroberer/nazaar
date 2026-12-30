package dev.codereview.related;

import static org.assertj.core.api.Assertions.assertThat;

import dev.codereview.pullrequest.PullRequest.Change;
import dev.codereview.pullrequest.PullRequest.ChangedFile;
import org.junit.jupiter.api.Test;

class SurroundingsTest {

    private static final String TEXT = "package shop;\n@Service\nclass Orders {\n    private int count;\n    @Transactional\n"
            + "    void change(int a) {\n        first();\n        second();\n        third();\n    }\n    void other() {\n"
            + "        hidden();\n".repeat(200) + "    }\n}\n";
    private static final String DIFF = "@@ -8,1 +8,1 @@\n-        old();\n+        second();\n";

    @Test
    void showsTheWholeChangedMethodAndOnlyTheDeclarationsOfOthers() {
        assertThat(Surroundings.of(file("Orders.java", TEXT, DIFF))).contains("    2  @Service", "private int count;",
                "@Transactional", "    7          first();", "    9          third();", "   11      void other() {")
                .doesNotContain("hidden()");
    }

    @Test
    void showsAShortFileUnlessTheChangedLinesAlreadyDo() {
        assertThat(Surroundings.of(file("a.yml", "a: 1\nb: 2\n", "@@ -1,1 +1,1 @@\n-a: 0\n+a: 1\n")))
                .isEqualTo("    1  a: 1\n    2  b: 2\n");
        assertThat(Surroundings.of(file("a.yml", "a: 1\n", "@@ -1,1 +1,1 @@\n-a: 0\n+a: 1\n"))).isEmpty();
    }

    private static ChangedFile file(String path, String content, String diff) {
        return new ChangedFile(path, path, Change.CHANGED, diff, content);
    }
}

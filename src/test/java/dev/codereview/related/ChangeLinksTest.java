package dev.codereview.related;

import static org.assertj.core.api.Assertions.assertThat;

import dev.codereview.pullrequest.PullRequest.Change;
import dev.codereview.pullrequest.PullRequest.ChangedFile;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ChangeLinksTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "class Codes {        | public static final String LIMIT = \"E7\";   | fail(Codes.LIMIT);",
        "interface Codes {    | String LIMIT = \"E7\";                       | fail(Codes.LIMIT);",
        "enum Codes {         | LIMIT(\"E7\", \"Too many\"),                | fail(Codes.LIMIT);",
        "enum Codes {         | OTHER, LIMIT;                               | fail(Codes.LIMIT);",
        "class Codes {        | private int limit;                          | int x = codes.getLimit(); // Codes",
        "class Codes {        | public <T> List<T> limit(T value) {         | codes.limit(x); // Codes",
        "interface Codes {    | void limit(int value);                      | codes.limit(x); // Codes",
        "class Codes {        | static final String LIMIT_NEW = \"E7\";     | fail(LIMIT_NEW);"})
    void findsTheUseInAnotherChangedFile(String start, String declaration, String use) {
        ChangeLinks links = new ChangeLinks(List.of(added("a/Codes.java", start, declaration, "}"),
                added("b/Service.java", "class Service {", use, "}")));

        assertThat(links.uses(List.of("a/Codes.java"))).anySatisfy(text -> assertThat(text)
                .containsIgnoringCase("limit").contains("(a/Codes.java line 2) is used in", "b/Service.java line 2: " + use));
        assertThat(links.linked(List.of("b/Service.java"))).containsExactly("a/Codes.java");
    }

    @Test
    void saysNothingAboutANameThatIsReallyUnused() {
        ChangeLinks links = new ChangeLinks(List.of(
                added("a/Codes.java", "class Codes {", "static final String LIMIT_NEW = \"E7\";", "}"),
                added("b/Service.java", "import static a.Codes.LIMIT_NEW;", "class Service {", "// LIMIT_NEW", "}")));

        assertThat(links.uses(List.of("a/Codes.java"))).noneMatch(text -> text.contains("LIMIT_NEW ("));
    }

    @Test
    void readsOnlyTheDiffWhenTheFileIsNotKnown() {
        ChangedFile service = new ChangedFile("b/Service.java", "b/Service.java", Change.CHANGED,
                "@@ -40,2 +41,2 @@\n void run() {\n-old();\n+fail(Codes.LIMIT);\n", null);
        ChangeLinks links = new ChangeLinks(List.of(added("a/Codes.java", "class Codes {", "static int LIMIT = 1;"), service));

        assertThat(links.uses(List.of("a/Codes.java"))).anyMatch(text -> text.contains("b/Service.java line 42: fail("));
    }

    private static ChangedFile added(String path, String... lines) {
        String text = String.join("\n", lines) + "\n";
        String diff = "@@ -0,0 +1,%d @@\n".formatted(lines.length)
                + text.lines().map(line -> "+" + line + "\n").collect(Collectors.joining());
        return new ChangedFile(path, path, Change.ADDED, diff, text);
    }
}

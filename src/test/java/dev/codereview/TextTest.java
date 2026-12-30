package dev.codereview;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class TextTest {

    private static final Path MAIN = Path.of("src/main");

    @Test
    void speaksBothLanguages() {
        Text text = Text.of("warning.not.reviewed", "A.java").then(Text.of("error.bitbucket.status", 1500));

        assertThat(text.in(Language.TURKISH.locale()))
                .isEqualTo("İncelenemedi: A.java. Bitbucket bir hata döndürdü (1500). Daha sonra tekrar deneyin.");
        assertThat(text).hasToString("Not reviewed: A.java. Bitbucket answered with an error (1500). Try again later.");
    }

    @Test
    void hasTheSameTextsInBothLanguages() throws IOException {
        Properties english = texts("messages.properties");
        Properties turkish = texts("messages_tr.properties");

        assertThat(turkish.stringPropertyNames()).isEqualTo(english.stringPropertyNames());
        for (String key : english.stringPropertyNames()) {
            assertThat(places(turkish.getProperty(key))).as(key).isEqualTo(places(english.getProperty(key)));
            assertThat(english.getProperty(key) + turkish.getProperty(key)).as(key).doesNotContain("'");
        }
    }

    @Test
    void hasEveryTextThatTheAppUses() throws IOException {
        Set<String> used = new TreeSet<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(path -> path.toString().matches(".*\\.(java|html)")).toList()) {
                String text = Files.readString(file);
                for (String pattern : List.of("#\\{([a-z.]+)[}(]",
                        "\"((?:error|warning|related|mark|sample)\\.[a-z.]+)\"")) {
                    Pattern.compile(pattern).matcher(text).results().map(found -> found.group(1)).forEach(used::add);
                }
            }
        }

        assertThat(used).hasSizeGreaterThan(80);
        assertThat(texts("messages.properties").stringPropertyNames()).containsAll(used);
    }

    private static Properties texts(String name) throws IOException {
        Properties texts = new Properties();
        try (Reader file = Files.newBufferedReader(MAIN.resolve("resources").resolve(name))) {
            texts.load(file);
        }
        return texts;
    }

    private static Set<String> places(String text) {
        return Pattern.compile("\\{(\\d)").matcher(text).results().map(MatchResult::group).collect(Collectors.toSet());
    }
}

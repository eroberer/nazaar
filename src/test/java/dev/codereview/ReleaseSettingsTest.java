package dev.codereview;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlMapFactoryBean;
import org.springframework.core.io.FileSystemResource;

/** The settings file in the download replaces the built-in one, so an old value there would undo a new default. */
class ReleaseSettingsTest {

    @Test
    void theDownloadHasTheSameReviewSettings() {
        assertThat(review("release/application.yml")).isNotEmpty()
                .isEqualTo(review("src/main/resources/application.yml"));
    }

    @Test
    void thePageShowsTheVersionOfTheProject() throws Exception {
        assertThat(Files.readString(Path.of("pom.xml"))).contains("<artifactId>nazaar</artifactId>\n  <version>"
                + app("src/main/resources/application.yml").get("version") + "</version>");
    }

    private static Map<?, ?> review(String path) {
        return (Map<?, ?>) app(path).get("review");
    }

    private static Map<?, ?> app(String path) {
        YamlMapFactoryBean yaml = new YamlMapFactoryBean();
        yaml.setResources(new FileSystemResource(path));
        return (Map<?, ?>) yaml.getObject().get("app");
    }
}

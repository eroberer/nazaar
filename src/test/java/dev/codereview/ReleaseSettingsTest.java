package dev.codereview;

import static org.assertj.core.api.Assertions.assertThat;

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

    private static Map<?, ?> review(String path) {
        YamlMapFactoryBean yaml = new YamlMapFactoryBean();
        yaml.setResources(new FileSystemResource(path));
        return (Map<?, ?>) ((Map<?, ?>) yaml.getObject().get("app")).get("review");
    }
}

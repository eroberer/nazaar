package dev.codereview.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.codereview.ReviewException;
import dev.codereview.pullrequest.PullRequest.ProjectSkill;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CompanySkillsTest {

    @Test
    void readsEverySkillInTheFolder(@TempDir Path folder) throws IOException {
        Files.writeString(Files.createDirectories(folder.resolve("security")).resolve("SKILL.md"), "Check input");
        Files.writeString(folder.resolve("notes.md"), "Not a skill");

        assertThat(new CompanySkills(folder.toString()).read())
                .containsExactly(new ProjectSkill("security", "Check input"));
    }

    @Test
    void readsNothingWithoutAFolder() {
        assertThat(new CompanySkills("").read()).isEmpty();
    }

    @Test
    void explainsAMissingFolder(@TempDir Path folder) {
        CompanySkills skills = new CompanySkills(folder.resolve("missing").toString());

        assertThatThrownBy(skills::read).isInstanceOf(ReviewException.class).hasMessageContaining("skills folder");
    }
}

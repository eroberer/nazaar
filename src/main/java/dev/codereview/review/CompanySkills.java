package dev.codereview.review;

import dev.codereview.ReviewException;
import dev.codereview.Text;
import dev.codereview.pullrequest.PullRequest.ProjectSkill;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Reads the extra SKILL.md files that apply to every project, from a folder on the computer that runs this app. */
@Component
class CompanySkills {

    private static final int MAX_DEPTH = 6;

    private final String folder;

    CompanySkills(@Value("${app.skills-folder:}") String folder) {
        this.folder = folder.strip();
    }

    List<ProjectSkill> read() {
        if (folder.isEmpty()) {
            return List.of();
        }
        try (Stream<Path> files = Files.walk(Path.of(folder), MAX_DEPTH)) {
            return files.filter(file -> file.getFileName().toString().equals("SKILL.md")).sorted()
                    .map(CompanySkills::skill).toList();
        } catch (IOException | UncheckedIOException e) {
            throw new ReviewException(Text.of("error.skills.folder", folder), e);
        }
    }

    private static ProjectSkill skill(Path file) {
        try {
            return new ProjectSkill(file.toAbsolutePath().getParent().getFileName().toString(), Files.readString(file));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}

package dev.codereview.bitbucket;

import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;

/** Knows which changed files are not worth a review, such as lock files and generated code. */
@Component
class SkippedFiles {

    private final AntPathMatcher matcher = new AntPathMatcher();
    private final List<String> patterns;

    SkippedFiles(@Value("${app.review.skip-files:}") List<String> patterns) {
        this.patterns = patterns.stream().map(String::strip).filter(pattern -> !pattern.isEmpty()).toList();
    }

    boolean contains(String path) {
        return patterns.stream().anyMatch(pattern -> matcher.match(pattern, path));
    }
}

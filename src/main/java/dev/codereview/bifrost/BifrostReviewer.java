package dev.codereview.bifrost;

import dev.codereview.ConnectionSettings;
import dev.codereview.Language;
import dev.codereview.ReviewException;
import dev.codereview.Text;
import dev.codereview.bifrost.ReviewPrompt.Part;
import dev.codereview.pullrequest.PullRequest;
import dev.codereview.pullrequest.PullRequest.ProjectSkill;
import dev.codereview.pullrequest.PullRequest.RelatedFile;
import dev.codereview.review.Finding;
import dev.codereview.review.Overview;
import dev.codereview.review.Progress;
import dev.codereview.review.RemovedFinding;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Reviews a pull request with the model behind the company's Bifrost gateway. */
@Component
public class BifrostReviewer {

    private final int maxRequestLength;
    private final int maxRelatedLength;
    private final int parallelRequests;
    private final Duration timeLimit;
    private final boolean checkFindings;

    BifrostReviewer(@Value("${app.review.max-request-length}") int maxRequestLength,
                    @Value("${app.review.max-related-length}") int maxRelatedLength,
                    @Value("${app.review.parallel-requests}") int parallelRequests,
                    @Value("${app.review.time-limit}") Duration timeLimit,
                    @Value("${app.review.check-findings}") boolean checkFindings) {
        this.maxRequestLength = maxRequestLength;
        this.maxRelatedLength = maxRelatedLength;
        this.parallelRequests = parallelRequests;
        this.timeLimit = timeLimit;
        this.checkFindings = checkFindings;
    }

    /**
     * @param unchecked those of the findings that the model has not checked yet
     * @param removed   the findings that turned out wrong when the model checked them
     * @param overview  what the pull request changes; null when the model did not say, or not yet
     * @param related   the related files that were sent to the model
     * @param complete  whether the model reviewed and checked everything
     */
    public record Review(List<Finding> findings, Set<Finding> unchecked, List<RemovedFinding> removed,
                         Overview overview, List<RelatedFile> related, boolean complete) {
    }

    /**
     * @param language what the model writes in
     * @param warnings receives what could not be reviewed
     * @param progress is told about each step
     * @param soFar    receives what is known each time the model has finished something
     */
    public Review review(PullRequest pullRequest, List<ProjectSkill> skills, Language language,
                         ConnectionSettings settings, List<Text> warnings, Consumer<Progress> progress,
                         Consumer<Review> soFar) {
        BifrostClient client = new BifrostClient(settings, timeLimit);
        // Skills go along with every request, so they get at most a quarter of it, and the changes get half.
        // The findings to check get a tenth, and related files get some of what is left.
        String instructions = ReviewPrompt.instructions(skills, language, maxRequestLength / 4, warnings);
        int maxQuestionLength = maxRequestLength - instructions.length();
        int maxPartLength = maxQuestionLength - (checkFindings ? maxRequestLength / 10 : 0);
        Set<RelatedFile> related = new LinkedHashSet<>();
        List<Part> parts = new ArrayList<>();
        for (Part part : ReviewPrompt.parts(pullRequest, maxRequestLength / 2, warnings)) {
            int maxLength = Math.min(maxPartLength, part.text().length() + maxRelatedLength);
            parts.add(ReviewPrompt.withRelated(part, pullRequest.related(), maxLength, related));
        }
        List<String> skillNames = skills.stream().map(ProjectSkill::name).toList();
        return new ReviewRun(client, instructions, language, parts, skillNames, List.copyOf(related),
                checkFindings ? maxQuestionLength : 0, progress, soFar).run(parallelRequests, timeLimit, warnings);
    }
}

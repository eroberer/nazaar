package dev.codereview.bifrost;

import dev.codereview.ConnectionSettings;
import dev.codereview.Language;
import dev.codereview.ReviewException;
import dev.codereview.Text;
import dev.codereview.bifrost.ReviewPrompt.Part;
import dev.codereview.pullrequest.PullRequest;
import dev.codereview.pullrequest.PullRequest.ProjectSkill;
import dev.codereview.pullrequest.PullRequest.RelatedFile;
import dev.codereview.related.ChangeLinks;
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
    private final List<Duration> retryWaits;

    BifrostReviewer(@Value("${app.review.max-request-length}") int maxRequestLength,
                    @Value("${app.review.max-related-length}") int maxRelatedLength,
                    @Value("${app.review.parallel-requests}") int parallelRequests,
                    @Value("${app.review.time-limit}") Duration timeLimit,
                    @Value("${app.review.check-findings}") boolean checkFindings,
                    @Value("${app.review.retry-waits}") List<Duration> retryWaits) {
        this.maxRequestLength = maxRequestLength;
        this.maxRelatedLength = maxRelatedLength;
        this.parallelRequests = parallelRequests;
        this.timeLimit = timeLimit;
        this.checkFindings = checkFindings;
        this.retryWaits = retryWaits;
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
        BifrostClient client = BifrostClient.forReview(settings, timeLimit, retryWaits);
        // Skills go along with every request and may fill half of it. The findings to check get a tenth. The changes get
        // most of what is left, and the rest is for what they have to do with other files.
        String instructions = ReviewPrompt.instructions(skills, language, maxRequestLength / 2, warnings);
        int maxQuestionLength = maxRequestLength - instructions.length();
        int maxPartLength = maxQuestionLength - (checkFindings ? maxRequestLength / 10 : 0);
        int maxChanges = Math.max(maxRequestLength / 4, Math.min(maxRequestLength / 2, maxPartLength * 2 / 3));
        ChangeLinks links = new ChangeLinks(pullRequest.files());
        Set<RelatedFile> related = new LinkedHashSet<>();
        List<Part> parts = new ArrayList<>();
        for (Part changes : ReviewPrompt.parts(pullRequest, links, maxChanges, warnings)) {
            int room = Math.max(0, maxPartLength - changes.text().length());
            Part part = ReviewPrompt.withOtherChanges(changes, pullRequest, links, room / 2);
            int maxLength = Math.min(maxPartLength, part.text().length() + maxRelatedLength);
            parts.add(ReviewPrompt.withRelated(part, pullRequest.related(), maxLength, related));
        }
        List<String> skillNames = skills.stream().map(ProjectSkill::name).toList();
        return new ReviewRun(client, instructions, language, parts, skillNames, List.copyOf(related),
                checkFindings ? maxQuestionLength : 0, progress, soFar).run(parallelRequests, timeLimit, warnings);
    }
}

package dev.codereview.review;

import dev.codereview.ConnectionSettings;
import dev.codereview.Language;
import dev.codereview.Text;
import dev.codereview.bifrost.BifrostReviewer;
import dev.codereview.bitbucket.BitbucketPullRequests;
import dev.codereview.pullrequest.PullRequest;
import dev.codereview.pullrequest.PullRequest.ProjectSkill;
import dev.codereview.pullrequest.PullRequestRef;
import dev.codereview.pullrequest.SamplePullRequest;
import dev.codereview.review.SharedReviews.Watcher;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;

@Service
public class ReviewService {

    private static final Comparator<Finding> MOST_URGENT_FIRST = Comparator.comparing(Finding::category)
            .thenComparing(Finding::file)
            .thenComparingInt(Finding::line);

    private final BitbucketPullRequests bitbucket;
    private final CompanySkills companySkills;
    private final BifrostReviewer bifrost;
    private final SharedReviews shared;
    private final SavedReviews saved;

    ReviewService(BitbucketPullRequests bitbucket, CompanySkills companySkills, BifrostReviewer bifrost,
                  SharedReviews shared, SavedReviews saved) {
        this.bitbucket = bitbucket;
        this.companySkills = companySkills;
        this.bifrost = bifrost;
        this.shared = shared;
        this.saved = saved;
    }

    /**
     * Reviews a pull request, or returns the saved review when nothing was committed since.
     *
     * @param language what the model writes in
     * @param again    whether to review even when there is a saved review
     * @param progress is told about each step, from more than one thread but never at the same time
     * @param soFar    receives the result so far, each time there is something new
     */
    public ReviewResult review(String url, Language language, boolean again, ConnectionSettings settings,
                               Consumer<Progress> progress, Consumer<ReviewResult> soFar) {
        PullRequestRef ref = PullRequestRef.parse(url);
        progress.accept(Progress.reading(ref.projectKey() + "/" + ref.repository() + " #" + ref.id()));
        if (!settings.hasBitbucket()) {
            return ReviewResult.sample(SamplePullRequest.create(ref), sorted(SampleFindings.create(language.locale())),
                    SampleFindings.overview(language.locale()));
        }
        // Bitbucket answers only when this user may read the pull request. Nothing below is safe without that.
        BitbucketPullRequests.Found found = bitbucket.find(ref, settings);
        Optional<ReviewResult> earlier = again ? Optional.empty() : saved.find(ref, found.commit(), language);
        if (earlier.isPresent()) {
            return earlier.get();
        }
        if (!settings.hasBifrost()) {
            return review(found, language, settings, new Watcher(progress, soFar));
        }
        SharedReviews.Key key = new SharedReviews.Key(ref, found.commit(), language);
        return shared.get(key, new Watcher(progress, soFar), watcher -> {
            ReviewResult result = review(found, language, settings, watcher);
            if (result.complete()) {
                saved.save(ref, found.commit(), language, result.toSave(settings.bifrostModel(), Instant.now()));
            }
            return result;
        });
    }

    private ReviewResult review(BitbucketPullRequests.Found found, Language language, ConnectionSettings settings,
                                Watcher watcher) {
        long start = System.nanoTime();
        List<ProjectSkill> shared = companySkills.read();
        PullRequest pullRequest = bitbucket.load(found, settings, watcher.progress());
        List<ProjectSkill> skills = Stream.concat(shared.stream(), pullRequest.skills().stream()).toList();
        List<Text> warnings = new ArrayList<>(pullRequest.warnings());
        if (!settings.hasBifrost()) {
            return ReviewResult.notReviewed(pullRequest, skills, warnings);
        }
        long loaded = System.nanoTime();
        BifrostReviewer.Review review = bifrost.review(pullRequest, skills, language, settings, warnings,
                watcher.progress(),
                part -> watcher.soFar().accept(result(pullRequest, skills, part, null, pullRequest.warnings())));
        ReviewTime time = new ReviewTime(Duration.ofNanos(loaded - start), Duration.ofNanos(System.nanoTime() - loaded));
        return result(pullRequest, skills, review, time, warnings);
    }

    /** @param time null while the review is running */
    private static ReviewResult result(PullRequest pullRequest, List<ProjectSkill> skills,
                                       BifrostReviewer.Review review, ReviewTime time, List<Text> warnings) {
        return new ReviewResult(pullRequest, skills, review.related(), sorted(review.findings()), review.unchecked(),
                review.removed(), review.overview(), time, time == null, review.complete() && pullRequest.complete(),
                warnings, false, null);
    }

    private static List<Finding> sorted(List<Finding> findings) {
        return findings.stream().sorted(MOST_URGENT_FIRST).toList();
    }
}

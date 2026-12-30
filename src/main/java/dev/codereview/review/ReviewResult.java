package dev.codereview.review;

import dev.codereview.Text;
import dev.codereview.pullrequest.PullRequest;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * @param skills   the project's skills together with the company's
 * @param related  the related files that were part of the review
 * @param findings the problems found; null when Bifrost is not set up, so nothing was reviewed
 * @param unchecked those of the findings that the model is still checking
 * @param removed  the findings that the model took back when it checked them
 * @param overview what the pull request changes; null when unknown
 * @param time     how long it took; null while the review is running or when the model was not asked
 * @param running  whether more findings can follow
 * @param complete whether nothing went wrong that a second try could improve
 * @param warnings what could not be read or reviewed
 * @param saved    when it was reviewed and with which model; null when it was reviewed just now
 * @param sample   whether this is the built-in example instead of a real pull request
 */
public record ReviewResult(PullRequest pullRequest, List<PullRequest.ProjectSkill> skills,
                           List<PullRequest.RelatedFile> related, List<Finding> findings,
                           Set<Finding> unchecked, List<RemovedFinding> removed, Overview overview, ReviewTime time,
                           boolean running, boolean complete, List<Text> warnings, boolean sample, Saved saved) {

    public record Saved(String model, Instant time) {
    }

    /** Leaves out the text of files and skills, which the page does not show. */
    ReviewResult toSave(String model, Instant time) {
        PullRequest pr = pullRequest;
        PullRequest small = new PullRequest(pr.ref(), pr.title(), "", pr.author(), pr.sourceBranch(), pr.targetBranch(),
                pr.files().stream().map(file -> new PullRequest.ChangedFile(file.path(), file.previousPath(),
                        file.change(), file.diff(), null)).toList(),
                pr.skipped(), List.of(), withoutText(pr.related()), pr.warnings(), pr.complete());
        return new ReviewResult(small, skills.stream().map(skill -> new PullRequest.ProjectSkill(skill.name(), "")).toList(),
                withoutText(related), findings, unchecked, removed, overview, this.time, running, complete, warnings,
                sample, new Saved(model, time));
    }

    private static List<PullRequest.RelatedFile> withoutText(List<PullRequest.RelatedFile> files) {
        return files.stream().map(file -> new PullRequest.RelatedFile(file.path(), file.reason(), "", Set.of(),
                List.of(), false)).toList();
    }

    static ReviewResult sample(PullRequest pullRequest, List<Finding> findings, Overview overview) {
        return new ReviewResult(pullRequest, pullRequest.skills(), List.of(), findings, Set.of(), List.of(), overview,
                null, false, false, List.of(), true, null);
    }

    static ReviewResult notReviewed(PullRequest pullRequest, List<PullRequest.ProjectSkill> skills,
                                    List<Text> warnings) {
        return new ReviewResult(pullRequest, skills, List.of(), null, Set.of(), List.of(), null, null, false, false,
                warnings, false, null);
    }

    /** Whether there was no changed text to send to the model, for example because every file was skipped. */
    public boolean nothingToReview() {
        return pullRequest.files().stream().allMatch(file -> file.diff().isEmpty());
    }

    /** The link to a finding in Bitbucket, or null for the sample, which is on no server. */
    public String link(Finding finding) {
        return sample ? null : pullRequest.link(finding.file(), finding.line());
    }

    /** The related files that the model did not open. It saw at most the lines that connect them to the change. */
    public List<PullRequest.RelatedFile> leftOut() {
        return pullRequest.related().stream().filter(file -> !related.contains(file)).toList();
    }

    public long count(Category category) {
        return findings.stream().filter(finding -> finding.category() == category).count();
    }
}

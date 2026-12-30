package dev.codereview.bitbucket;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** The parts of Bitbucket's JSON answers that this app uses. */
final class BitbucketAnswers {

    private BitbucketAnswers() {
    }

    record PullRequestAnswer(long id, String title, String description, long createdDate, long updatedDate,
                             Participant author, Ref fromRef, Ref toRef) {

        /** When it was opened or last changed. */
        long lastChange() {
            return Math.max(createdDate, updatedDate);
        }

        String authorName() {
            return author == null || author.user() == null ? null : author.user().displayName();
        }
    }

    record PullRequestPage(List<PullRequestAnswer> values, boolean isLastPage, Integer nextPageStart) {
    }

    record Participant(User user) {
    }

    record User(String displayName) {
    }

    record Ref(String id, String displayId, String latestCommit, Repository repository) {
    }

    record Repository(String slug, Project project) {
    }

    record Project(String key) {
    }

    record FilePage(List<String> values, boolean isLastPage, Integer nextPageStart) {
    }

    record DiffAnswer(List<FileDiff> diffs, boolean truncated) {
    }

    /** {@code source} is null for a new file, and {@code destination} is null for a deleted one. */
    record FileDiff(Path source, Path destination, List<Hunk> hunks, boolean truncated) {
    }

    record Path(@JsonProperty("toString") String value) {
    }

    record Hunk(int sourceLine, int sourceSpan, int destinationLine, int destinationSpan, List<Segment> segments,
                boolean truncated) {
    }

    record Segment(String type, List<Line> lines, boolean truncated) {
    }

    record Line(String line) {
    }
}

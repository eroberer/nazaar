package dev.codereview.pullrequest;

import java.time.Instant;

/**
 * One line in the list of open pull requests.
 *
 * @param updated when it was opened or last changed
 * @param commit the newest commit of the pull request
 */
public record OpenPullRequest(PullRequestRef ref, String title, String author, Instant updated,
                              String commit) {
}

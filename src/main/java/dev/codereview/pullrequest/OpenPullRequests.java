package dev.codereview.pullrequest;

import java.util.List;

/** @param next how many come before the next page, or null when this is the last one */
public record OpenPullRequests(List<OpenPullRequest> values, Integer next) {
}

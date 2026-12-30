package dev.codereview.pullrequest;

import java.util.List;

/** @param next where the next page starts, or null when this is the last one */
public record OpenPullRequests(List<OpenPullRequest> values, Integer next) {
}

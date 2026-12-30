package dev.codereview.review;

/** A finding that the model took back when it checked its own work, and why. The reason may be null. */
public record RemovedFinding(Finding finding, String reason) {
}

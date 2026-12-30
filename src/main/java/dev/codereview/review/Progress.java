package dev.codereview.review;

/**
 * Where a running review is, to show to the user while they wait.
 *
 * @param title the name of the pull request, or null when it has not changed
 * @param done  how many parts the model has finished
 * @param parts how many parts the pull request was split into; 0 until that is known
 * @param elapsed for how many seconds the review was running already when this user joined it; 0 when unknown
 */
public record Progress(Step step, String title, int done, int parts, long elapsed) {

    public enum Step {
        QUEUED, READING, RELATED, DOWNLOAD, MODEL, CHECK
    }

    /** Too many other reviews are running, so this one has to wait. */
    static Progress queued() {
        return new Progress(Step.QUEUED, null, 0, 0, 0);
    }

    Progress forNewcomer(String knownTitle, long seconds) {
        return new Progress(step, title == null ? knownTitle : title, done, parts, seconds);
    }

    public static Progress reading(String title) {
        return new Progress(Step.READING, title, 0, 0, 0);
    }

    public static Progress findingRelated() {
        return new Progress(Step.RELATED, null, 0, 0, 0);
    }

    /** A repository that is new to this computer is being downloaded, which can take longer. */
    public static Progress downloading() {
        return new Progress(Step.DOWNLOAD, null, 0, 0, 0);
    }

    public static Progress waitingForModel(int done, int parts) {
        return new Progress(Step.MODEL, null, done, parts, 0);
    }

    public static Progress checkingFindings() {
        return new Progress(Step.CHECK, null, 0, 0, 0);
    }
}

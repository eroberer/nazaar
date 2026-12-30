package dev.codereview.review;

/**
 * Where a running review is, to show to the user while they wait.
 *
 * @param title the name of the pull request, or null when it has not changed
 * @param done  how many parts the model has finished
 * @param parts how many parts the pull request was split into; 0 until that is known
 */
public record Progress(Step step, String title, int done, int parts) {

    public enum Step {
        READING, RELATED, DOWNLOAD, MODEL, CHECK
    }

    public static Progress reading(String title) {
        return new Progress(Step.READING, title, 0, 0);
    }

    public static Progress findingRelated() {
        return new Progress(Step.RELATED, null, 0, 0);
    }

    /** A repository that is new to this computer is being downloaded, which can take longer. */
    public static Progress downloading() {
        return new Progress(Step.DOWNLOAD, null, 0, 0);
    }

    public static Progress waitingForModel(int done, int parts) {
        return new Progress(Step.MODEL, null, done, parts);
    }

    public static Progress checkingFindings() {
        return new Progress(Step.CHECK, null, 0, 0);
    }
}

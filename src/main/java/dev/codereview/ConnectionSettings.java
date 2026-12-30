package dev.codereview;

/** What the user entered in Settings. It arrives with each review request and is never stored or logged. */
public record ConnectionSettings(String bitbucketUrl, String bitbucketToken, String bifrostUrl, String bifrostKey,
                                 String bifrostModel) {

    public ConnectionSettings {
        bitbucketUrl = clean(bitbucketUrl);
        bitbucketToken = clean(bitbucketToken);
        bifrostUrl = clean(bifrostUrl);
        bifrostKey = clean(bifrostKey);
        bifrostModel = clean(bifrostModel);
    }

    public boolean hasBitbucket() {
        return !bitbucketUrl.isEmpty();
    }

    public boolean hasBifrost() {
        return !bifrostUrl.isEmpty();
    }

    /** Leaves the token and key out, so that they cannot reach a log by accident. */
    @Override
    public String toString() {
        return "ConnectionSettings[bitbucketUrl=" + bitbucketUrl + ", bifrostUrl=" + bifrostUrl
                + ", bifrostModel=" + bifrostModel + "]";
    }

    private static String clean(String value) {
        return value == null ? "" : value.strip();
    }
}

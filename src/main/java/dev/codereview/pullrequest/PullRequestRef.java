package dev.codereview.pullrequest;

import dev.codereview.ReviewException;
import dev.codereview.Text;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Identifies one pull request on a self-hosted Bitbucket server. Its links look like
 * {@code /projects/KEY/repos/repo/pull-requests/1}, or {@code /users/name/repos/...} for personal repositories.
 *
 * @param server     the server's address, such as {@code https://git.example.com/bitbucket}
 * @param projectKey the project key, or {@code ~name} for a personal repository, as Bitbucket's API expects
 */
public record PullRequestRef(String server, String projectKey, String repository, long id) {

    private static final String NAME = "([A-Za-z0-9._~-]+)";
    private static final Pattern PATH = Pattern.compile(
            "(/.*)?/(projects|users)/" + NAME + "/repos/" + NAME + "/pull-requests/(\\d{1,18})(?:/.*)?");

    /** The link to this pull request, the reverse of {@link #parse}. */
    public String url() {
        String owner = projectKey.startsWith("~") ? "/users/" + projectKey.substring(1) : "/projects/" + projectKey;
        return server + owner + "/repos/" + repository + "/pull-requests/" + id;
    }

    public static PullRequestRef parse(String url) {
        URI uri = webAddress(url);
        Matcher path = uri == null ? null : PATH.matcher(uri.getPath());
        if (path == null || !path.matches()) {
            throw new ReviewException(Text.of("error.link"));
        }
        String context = path.group(1) == null ? "" : path.group(1);
        String owner = path.group(2).equals("users") ? "~" + path.group(3) : path.group(3);
        return new PullRequestRef(server(uri, context), owner, path.group(4), Long.parseLong(path.group(5)));
    }

    /** Writes a server address the same way as {@link #server()}, so that the two can be compared. */
    public static String normalizeServer(String url) {
        URI uri = webAddress(url);
        if (uri == null) {
            throw new ReviewException(Text.of("error.bitbucket.address"));
        }
        return server(uri, uri.getPath().replaceAll("/+$", ""));
    }

    private static URI webAddress(String url) {
        try {
            URI uri = new URI(url == null ? "" : url.strip());
            boolean web = "https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme());
            return web && uri.getHost() != null && uri.getUserInfo() == null ? uri : null;
        } catch (URISyntaxException e) {
            return null;
        }
    }

    private static String server(URI uri, String context) {
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        boolean defaultPort = uri.getPort() == -1 || uri.getPort() == (scheme.equals("https") ? 443 : 80);
        return scheme + "://" + uri.getHost().toLowerCase(Locale.ROOT) + (defaultPort ? "" : ":" + uri.getPort()) + context;
    }
}

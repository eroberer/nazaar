package dev.codereview.pullrequest;

import dev.codereview.Text;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.web.util.UriUtils;

/**
 * Everything the reviewer needs to know about a pull request.
 *
 * @param skipped  the paths of changed files that are not worth a review, such as lock files
 * @param skills   the review rules that apply to this project
 * @param related  unchanged files that use the changed code or are used by it, the most relevant first
 * @param warnings what could not be read
 * @param author   null when unknown
 * @param complete whether trying again could not read more
 */
public record PullRequest(PullRequestRef ref, String title, String description, String author, String sourceBranch,
                          String targetBranch, List<ChangedFile> files, List<String> skipped,
                          List<ProjectSkill> skills, List<RelatedFile> related, List<Text> warnings,
                          boolean complete) {

    private static final Pattern HUNK = Pattern.compile("@@ -(\\d+)(?:,\\d+)? \\+(\\d+)(?:,\\d+)? @@");

    /** The link to a line of a changed file, in Bitbucket's view of the changes. */
    public String link(String path, int line) {
        String anchor = files.stream().filter(file -> file.path().equals(path)).findFirst()
                .map(file -> file.anchor(line)).orElse("");
        return ref.url() + "/diff#" + UriUtils.encodePath(path, StandardCharsets.UTF_8) + anchor;
    }

    /**
     * @param previousPath the path before the change; the same as the path unless the file was moved
     * @param diff    the changed lines in unified diff format; empty for a binary file
     * @param content the whole new file; null when it was deleted, is binary, or could not be read
     */
    public record ChangedFile(String path, String previousPath, Change change, String diff, String content) {

        /**
         * The end of a link to a line in Bitbucket's view of the changes. Bitbucket counts added lines as in the new
         * file ({@code t}) and lines that did not change as in the old file ({@code f}).
         *
         * @param line the line number in the new file
         * @return empty when the line is not among the changes shown
         */
        String anchor(int line) {
            int before = 0;
            int after = 0;
            for (String text : diff.lines().toList()) {
                Matcher hunk = HUNK.matcher(text);
                if (hunk.lookingAt()) {
                    before = Integer.parseInt(hunk.group(1));
                    after = Integer.parseInt(hunk.group(2));
                } else if (text.startsWith("-")) {
                    before++;
                } else if (after == line && line > 0) {
                    return text.startsWith("+") ? "?t=" + line : "?f=" + before;
                } else {
                    after++;
                    before += text.startsWith("+") ? 0 : 1;
                }
            }
            return "";
        }

        public long added() {
            return count('+');
        }

        public long removed() {
            return count('-');
        }

        private long count(char marker) {
            return diff.lines().filter(line -> !line.isEmpty() && line.charAt(0) == marker).count();
        }
    }

    /**
     * @param reason       how it relates to the change, such as "Uses OrderService"
     * @param text         the file, or the parts that matter when it is long
     * @param changedPaths the changed files it relates to
     * @param uses         the few lines that connect it to the change, with their numbers
     * @param atRisk       whether it uses something that is gone or is declared differently now
     */
    public record RelatedFile(String path, Text reason, String text, Set<String> changedPaths, List<String> uses,
                              boolean atRisk) {
    }

    public enum Change {
        ADDED, CHANGED, MOVED, DELETED;

        public Text label() {
            return Text.of("change." + name());
        }
    }

    public record ProjectSkill(String name, String content) {
    }
}

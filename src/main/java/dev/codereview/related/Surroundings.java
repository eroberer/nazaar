package dev.codereview.related;

import dev.codereview.pullrequest.PullRequest.ChangedFile;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The parts of a changed file that a reviewer needs next to the changed lines: the whole methods around them, and what
 * else the file declares. This is much shorter than the file.
 */
public final class Surroundings {

    private static final Pattern HUNK = Pattern.compile("@@ -\\d+(?:,\\d+)? \\+(\\d+)(?:,\\d+)? @@.*");
    private static final int SHORT_FILE = 2_000;
    private static final int MAX_LENGTH = 16_000;

    private Surroundings() {
    }

    /** Returns numbered lines of the new file, or an empty text when the changed lines already show what matters. */
    public static String of(ChangedFile file) {
        if (file.content() == null) {
            return "";
        }
        List<String> lines = file.content().lines().toList();
        Set<Integer> shown = new HashSet<>();
        Set<Integer> changed = new HashSet<>();
        readDiff(file.diff(), shown, changed);
        Set<Integer> chosen = new TreeSet<>();
        if (file.content().length() <= SHORT_FILE) {
            addAll(chosen, 0, lines.size() - 1);
            return shown.containsAll(chosen) ? "" : numbered(lines, chosen);
        }
        if (!RelatedFinder.isSource(file.path()) || file.path().endsWith(".xml")) {
            return "";
        }
        boolean inEnum = SourceFile.containsWord(file.content(), "enum");
        int next = 0;
        for (Member member : Member.in(lines, SourceFile.of(file.path(), "").type())) {
            addDeclarations(chosen, lines, next, member.start(), file.path(), inEnum, shown);
            Set<Integer> body = new TreeSet<>();
            addAll(body, member.start(), member.end());
            if (body.stream().noneMatch(changed::contains)) {
                addAll(chosen, member.start(), member.start() + member.head().size() - 1);
                chosen.removeIf(line -> line >= member.start() && shown.contains(line));
            } else if (!shown.containsAll(body)) {
                chosen.addAll(body);
            }
            next = member.end() + 1;
        }
        addDeclarations(chosen, lines, next, lines.size(), file.path(), inEnum, shown);
        return chosen.isEmpty() ? "" : numbered(lines, chosen);
    }

    private static void addDeclarations(Set<Integer> chosen, List<String> lines, int start, int end, String path,
                                        boolean inEnum, Set<Integer> shown) {
        for (int i = start; i < end; i++) {
            String line = lines.get(i);
            if (!shown.contains(i)
                    && (line.stripLeading().startsWith("@") || !Declaration.in(line, path, inEnum).isEmpty())) {
                chosen.add(i);
            }
        }
    }

    private static void addAll(Set<Integer> chosen, int first, int last) {
        for (int i = first; i <= last; i++) {
            chosen.add(i);
        }
    }

    /** Collects the lines of the new file that the diff shows, and those where something was added or removed. */
    private static void readDiff(String diff, Set<Integer> shown, Set<Integer> changed) {
        int index = 0;
        for (String line : diff.lines().toList()) {
            Matcher hunk = HUNK.matcher(line);
            if (hunk.matches()) {
                index = Integer.parseInt(hunk.group(1)) - 1;
            } else if (line.startsWith("-")) {
                changed.add(index);
            } else {
                shown.add(index);
                if (line.startsWith("+")) {
                    changed.add(index);
                }
                index++;
            }
        }
    }

    private static String numbered(List<String> lines, Set<Integer> chosen) {
        StringBuilder text = new StringBuilder();
        int next = 0;
        for (int i : chosen) {
            if (text.length() + lines.get(i).length() > MAX_LENGTH) {
                return text.append("...\n").toString();
            }
            text.append(i > next ? "...\n" : "").append("%5d  ".formatted(i + 1)).append(lines.get(i)).append('\n');
            next = i + 1;
        }
        return next < lines.size() ? text.append("...\n").toString() : text.toString();
    }
}

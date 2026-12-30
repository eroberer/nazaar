package dev.codereview.related;

import dev.codereview.pullrequest.PullRequest.ChangedFile;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * How the changed files of one pull request depend on each other. A constant that is new in one file is often used in
 * another, and a reviewer who sees only the first would call it unused.
 */
public final class ChangeLinks {

    private static final Pattern HUNK = Pattern.compile("@@ -\\d+(?:,\\d+)? \\+(\\d+)(?:,\\d+)? @@.*");
    private static final Pattern WORD = Pattern.compile("\\w+");
    private static final int MIN_NAME = 3;
    private static final int MAX_NAMES = 1_000;
    private static final int MAX_USES = 3;
    private static final int MAX_LINE = 160;
    private static final int MENTIONS_TYPE = 3;

    private final Map<String, NewFile> files = new LinkedHashMap<>();
    private final List<Name> names = new ArrayList<>();
    /** For each file, the files it uses or is used by, with a weight. */
    private final Map<String, Map<String, Integer>> links = new HashMap<>();

    private record Line(int number, String text) {
    }

    /** A changed file as it is after the change, or as much of it as is known. */
    private record NewFile(ChangedFile changed, String type, String text, List<Line> lines, Set<String> words) {

        /** Like searching the text, but fast enough to ask for every name in every file. */
        private boolean mentions(String name) {
            return WORD.matcher(name).matches() ? words.contains(name) : SourceFile.containsWord(text, name);
        }

        /** Whether it is worth looking for a use of the name line by line. */
        private boolean mayUse(Declaration declaration) {
            String name = declaration.name();
            String end = Character.toUpperCase(name.charAt(0)) + name.substring(1);
            return mentions(name) || declaration.kind() == Declaration.Kind.FIELD
                    && (words.contains("get" + end) || words.contains("is" + end) || words.contains("set" + end));
        }
    }

    private record Use(String path, Line line) {
    }

    private record Name(String path, int line, Declaration declaration, List<Use> uses) {

        private boolean isUsedElsewhere() {
            return uses.stream().anyMatch(use -> !use.path.equals(path));
        }
    }

    public ChangeLinks(List<ChangedFile> changedFiles) {
        for (ChangedFile file : changedFiles) {
            if (!file.diff().isEmpty()) {
                List<Line> lines = file.content() == null ? shownLines(file.diff(), false) : allLines(file.content());
                String text = lines.stream().map(Line::text).collect(Collectors.joining("\n"));
                files.put(file.path(), new NewFile(file, SourceFile.of(file.path(), "").type(), text, lines,
                        WORD.matcher(text).results().map(MatchResult::group).collect(Collectors.toSet())));
            }
        }
        for (NewFile file : files.values()) {
            boolean inEnum = SourceFile.containsWord(file.text, "enum");
            for (Line line : shownLines(file.changed.diff(), true)) {
                for (Declaration declaration : Declaration.in(line.text, file.changed.path(), inEnum)) {
                    if (declaration.name().length() >= MIN_NAME && names.size() < MAX_NAMES) {
                        names.add(name(file, line, declaration));
                    }
                }
            }
        }
        for (NewFile user : files.values()) {
            for (NewFile used : files.values()) {
                if (user != used && used.type.length() >= MIN_NAME && user.mentions(used.type)) {
                    link(user.changed.path(), used.changed.path(), MENTIONS_TYPE);
                }
            }
        }
        for (Name name : names) {
            name.uses.stream().map(Use::path).distinct().filter(path -> !path.equals(name.path))
                    .forEach(path -> link(path, name.path, 1));
        }
    }

    private Name name(NewFile owner, Line line, Declaration declaration) {
        List<Use> elsewhere = new ArrayList<>();
        List<Use> here = new ArrayList<>();
        for (NewFile file : files.values()) {
            boolean own = file == owner;
            if (!file.mayUse(declaration)
                    || !own && !declaration.isUnmistakable() && !file.mentions(owner.type)) {
                continue;
            }
            for (Line candidate : file.lines) {
                String text = candidate.text.strip();
                boolean uses = own ? candidate.number != line.number && SourceFile.containsWord(text, declaration.name())
                        : declaration.isUsedIn(text);
                if (uses && !text.startsWith("import ") && !Declaration.isComment(text)) {
                    (own ? here : elsewhere).add(new Use(file.changed.path(), candidate));
                }
            }
        }
        elsewhere.addAll(here);
        return new Name(owner.changed.path(), line.number, declaration, elsewhere);
    }

    private void link(String one, String other, int weight) {
        links.computeIfAbsent(one, path -> new LinkedHashMap<>()).merge(other, weight, Integer::sum);
        links.computeIfAbsent(other, path -> new LinkedHashMap<>()).merge(one, weight, Integer::sum);
    }

    /** The files in an order that keeps those that belong together next to each other. */
    public List<ChangedFile> grouped() {
        Set<String> order = new LinkedHashSet<>();
        for (String start : files.keySet()) {
            List<String> waiting = new ArrayList<>(List.of(start));
            while (!waiting.isEmpty()) {
                String path = waiting.remove(0);
                if (order.add(path)) {
                    waiting.addAll(0, linked(Set.of(path)));
                }
            }
        }
        return order.stream().map(path -> files.get(path).changed).toList();
    }

    /** The other changed files that the given ones use or are used by, the closest first. */
    public List<String> linked(Collection<String> paths) {
        Map<String, Integer> found = new LinkedHashMap<>();
        for (String path : new LinkedHashSet<>(paths)) {
            links.getOrDefault(path, Map.of()).forEach((other, weight) -> found.merge(other, weight, Integer::sum));
        }
        found.keySet().removeAll(new LinkedHashSet<>(paths));
        return found.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .map(Map.Entry::getKey).toList();
    }

    /** The parts of a changed file, after the change, that have to do with the given files. */
    public String excerpt(String path, Collection<String> others, int maxLength) {
        NewFile file = files.get(path);
        Set<String> words = new LinkedHashSet<>();
        for (Name name : names) {
            boolean between = name.path.equals(path) ? name.uses.stream().anyMatch(use -> others.contains(use.path))
                    : others.contains(name.path) && name.uses.stream().anyMatch(use -> use.path.equals(path));
            if (between) {
                words.add(name.declaration.name());
            }
        }
        others.stream().filter(files::containsKey).forEach(other -> words.add(files.get(other).type));
        return RelatedFinder.excerpt(file.text, words, maxLength);
    }

    /** Says for each name that is new or changed in the given files, or used there, where the pull request uses it. */
    public List<String> uses(Collection<String> paths) {
        return names.stream().filter(name -> !name.uses.isEmpty())
                .filter(name -> paths.contains(name.path)
                        || name.uses.stream().anyMatch(use -> paths.contains(use.path)))
                .sorted(Comparator.comparing(name -> !name.isUsedElsewhere()))
                .map(ChangeLinks::describe).toList();
    }

    private static String describe(Name name) {
        String uses = name.uses.stream().limit(MAX_USES).map(use -> {
            String code = use.line.text.strip();
            return use.path + " line " + use.line.number + ": "
                    + (code.length() <= MAX_LINE ? code : code.substring(0, MAX_LINE) + "...");
        }).collect(Collectors.joining("\n    "));
        int more = name.uses.size() - MAX_USES;
        return "- " + name.declaration.name() + " (" + name.path + " line " + name.line + ") is used in\n    " + uses
                + (more > 0 ? "\n    and " + more + " more places" : "");
    }

    private static List<Line> allLines(String text) {
        List<Line> lines = new ArrayList<>();
        text.lines().forEach(line -> lines.add(new Line(lines.size() + 1, line)));
        return lines;
    }

    /** The lines of the new file that the diff shows. */
    private static List<Line> shownLines(String diff, boolean onlyAdded) {
        List<Line> lines = new ArrayList<>();
        int number = 1;
        for (String line : diff.lines().toList()) {
            Matcher hunk = HUNK.matcher(line);
            if (hunk.matches()) {
                number = Integer.parseInt(hunk.group(1));
            } else if (!line.startsWith("-")) {
                if (!onlyAdded || line.startsWith("+")) {
                    lines.add(new Line(number, line.isEmpty() ? "" : line.substring(1)));
                }
                number++;
            }
        }
        return lines;
    }
}

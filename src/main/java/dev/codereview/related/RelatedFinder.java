package dev.codereview.related;

import dev.codereview.Text;
import dev.codereview.pullrequest.PullRequest.ChangedFile;
import dev.codereview.pullrequest.PullRequest.RelatedFile;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Finds unchanged files that matter for a review: those that use the changed code, where regressions show up, and
 * those that the changed code uses. It also goes one step further, to files that use the changed code through another
 * class.
 */
public final class RelatedFinder {

    private static final Pattern SOURCE = Pattern.compile(".*\\.(java|kt|groovy|scala|cs|ts|tsx|js|jsx|xml)");
    private static final int MAX_EXCERPT = 12_000;
    private static final int MAX_INDIRECT_EXCERPT = 4_000;
    private static final int MAX_CALLERS = 5;
    private static final int MAX_INDIRECT = 5;
    private static final int DIRECT_FIRST = 6;
    private static final int LINES_AROUND = 8;
    private static final int MAX_USES = 4;
    private static final int MAX_LINE = 160;

    private static final int USES_TYPE = 10;
    private static final int USES_SUPERTYPE = 6;
    private static final int USES_CHANGED_MEMBER = 5;
    private static final int IS_SUPERTYPE = 7;
    private static final int TEST_PENALTY = 6;

    private RelatedFinder() {
    }

    /** Whether a file can take part in the search. */
    public static boolean isSource(String path) {
        return SOURCE.matcher(path).matches();
    }

    /**
     * @param sources the source files of the target branch, by path
     * @return the most relevant files first
     */
    public static List<RelatedFile> find(List<ChangedFile> changedFiles, Map<String, String> sources) {
        Set<String> changedPaths = new HashSet<>();
        List<ChangedCode> changes = new ArrayList<>();
        for (ChangedFile file : changedFiles) {
            changedPaths.add(file.path());
            changedPaths.add(file.previousPath());
            if (isSource(file.path()) && !file.path().endsWith(".xml") && !file.diff().isEmpty()) {
                changes.add(ChangedCode.of(file, sources.get(file.previousPath())));
            }
        }
        List<SourceFile> others = sources.entrySet().stream().filter(entry -> !changedPaths.contains(entry.getKey()))
                .map(entry -> SourceFile.of(entry.getKey(), entry.getValue())).toList();

        List<Match> users = new ArrayList<>();
        List<Match> used = new ArrayList<>();
        Map<ChangedCode, List<SourceFile>> supertypes = new HashMap<>();
        for (ChangedCode change : changes) {
            supertypes.put(change, supertypes(change, others));
        }
        for (SourceFile file : others) {
            Match user = new Match(file, "related.uses");
            Match needed = new Match(file, "related.used");
            for (ChangedCode change : changes) {
                scoreUser(user, change, supertypes.get(change));
                scoreUsed(needed, change);
            }
            if (user.score > 0 && user.score >= needed.score) {
                users.add(user);
            } else if (needed.score > 0) {
                used.add(needed);
            }
        }
        Comparator<Match> bestFirst = Comparator.comparingInt((Match match) -> -match.score)
                .thenComparing(match -> match.file.path());
        users.sort(bestFirst);
        used.sort(bestFirst);
        List<RelatedFile> files = alternate(users, used);
        List<RelatedFile> indirect = indirect(users, others, files).stream().sorted(bestFirst).limit(MAX_INDIRECT)
                .map(match -> match.toRelatedFile(MAX_INDIRECT_EXCERPT)).toList();
        // Not at the very end, where the size limit of a request would leave them out.
        files.addAll(Math.min(DIRECT_FIRST, files.size()), indirect);
        return files;
    }

    /** Finds the files that call the methods in which the best direct users use the changed code. */
    private static List<Match> indirect(List<Match> users, List<SourceFile> others, List<RelatedFile> direct) {
        Set<String> known = direct.stream().map(RelatedFile::path).collect(Collectors.toSet());
        List<SourceFile> rest = others.stream().filter(file -> !file.isTest() && !known.contains(file.path())).toList();
        Map<String, Match> found = new HashMap<>();
        users.stream().filter(user -> !user.called.isEmpty() && !user.file.isTest()).limit(MAX_CALLERS)
                .forEach(user -> {
                    ChangedCode caller = ChangedCode.caller(user.file, user.called);
                    List<SourceFile> supertypes = supertypes(caller, others);
                    for (SourceFile file : caller.methods().isEmpty() ? List.<SourceFile>of() : rest) {
                        Match match = new Match(file, "related.uses");
                        scoreUser(match, caller, supertypes);
                        if (!match.called.isEmpty() && !found.containsKey(file.path())) {
                            match.through = user;
                            found.put(file.path(), match);
                        }
                    }
                });
        return new ArrayList<>(found.values());
    }

    private static List<SourceFile> supertypes(ChangedCode change, List<SourceFile> others) {
        return others.stream().filter(file -> change.supertypes().contains(file.type())
                && change.file().mentions(file.packageName(), file.type())).toList();
    }

    private static void scoreUser(Match match, ChangedCode change, List<SourceFile> supertypes) {
        Set<String> names = new LinkedHashSet<>();
        int score = 0;
        for (String type : change.types()) {
            if (match.file.mentions(change.file().packageName(), type)) {
                score = USES_TYPE;
                names.add(type);
            }
        }
        for (SourceFile supertype : supertypes) {
            if (supertype != match.file && match.file.mentions(supertype.packageName(), supertype.type())) {
                score = Math.max(score, USES_SUPERTYPE);
                names.add(supertype.type());
            }
        }
        if (score == 0) {
            return;
        }
        match.words.addAll(names);
        Set<String> called = change.usedBy(match.file, names);
        match.called.addAll(called);
        match.words.addAll(called);
        score += USES_CHANGED_MEMBER * called.size();
        match.atRisk |= change.breaks(match.file, called);
        match.add(match.file.isTest() ? score - TEST_PENALTY : score, change, names.iterator().next());
    }

    private static void scoreUsed(Match match, ChangedCode change) {
        String type = match.file.type();
        int score = change.used().getOrDefault(type, 0);
        if (change.supertypes().contains(type)) {
            score = Math.max(score, IS_SUPERTYPE);
        }
        if (score > 0 && change.file().mentions(match.file.packageName(), type)) {
            match.words.add(type);
            match.words.addAll(change.calls());
            match.declared.addAll(change.calls());
            match.add(score, change, change.file().type());
        }
    }

    /** Takes from both lists in turn, so that neither direction crowds out the other. */
    private static List<RelatedFile> alternate(List<Match> users, List<Match> used) {
        List<RelatedFile> files = new ArrayList<>();
        for (int i = 0; i < Math.max(users.size(), used.size()); i++) {
            for (List<Match> list : List.of(users, used)) {
                if (i < list.size()) {
                    files.add(list.get(i).toRelatedFile(MAX_EXCERPT));
                }
            }
        }
        return files;
    }

    /** Returns a short file whole, and only the parts around the given words of a long one. */
    static String excerpt(String text, Collection<String> words, int maxLength) {
        if (text.length() <= maxLength) {
            return text;
        }
        List<String> lines = text.lines().toList();
        StringBuilder excerpt = new StringBuilder();
        int next = 0;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.startsWith("import ") || words.stream().noneMatch(word -> SourceFile.containsWord(line, word))) {
                continue;
            }
            int start = Math.max(next, i - LINES_AROUND);
            int end = Math.min(lines.size(), i + LINES_AROUND + 1);
            if (start > next) {
                excerpt.append("...\n");
            }
            for (int j = start; j < end; j++) {
                if (excerpt.length() + lines.get(j).length() > maxLength) {
                    return excerpt.append("...\n").toString();
                }
                excerpt.append(lines.get(j)).append('\n');
            }
            next = Math.max(next, end);
        }
        return next < lines.size() ? excerpt.append("...\n").toString() : excerpt.toString();
    }

    private static final class Match {

        private final SourceFile file;
        private final String relation;
        private final Set<String> changedPaths = new LinkedHashSet<>();
        private final Set<String> names = new LinkedHashSet<>();
        private final Set<String> words = new LinkedHashSet<>();
        /** The changed methods and fields that the file uses. */
        private final Set<String> called = new LinkedHashSet<>();
        /** The methods that the changed code calls, of which the file may declare some. */
        private final Set<String> declared = new LinkedHashSet<>();
        private boolean atRisk;
        /** The direct user that connects this file to the change; null when it uses the change itself. */
        private Match through;
        private int score;

        private Match(SourceFile file, String relation) {
            this.file = file;
            this.relation = relation;
        }

        private void add(int points, ChangedCode change, String name) {
            score += points;
            changedPaths.add(change.file().path());
            names.add(name);
        }

        private RelatedFile toRelatedFile(int maxLength) {
            String own = String.join(", ", names);
            Text reason = through == null ? Text.of(relation, own)
                    : Text.of("related.indirect", own, String.join(", ", through.names));
            return new RelatedFile(file.path(), reason, excerpt(file.text(), words, maxLength),
                    Set.copyOf(through == null ? changedPaths : through.changedPaths), uses(),
                    through == null && atRisk);
        }

        /** The few lines that show how the file and the change depend on each other. */
        private List<String> uses() {
            List<String> lines = file.text().lines().toList();
            List<String> uses = new ArrayList<>();
            for (int i = 0; i < lines.size() && uses.size() < MAX_USES; i++) {
                String line = lines.get(i);
                boolean matters = !called.isEmpty() ? called.stream().anyMatch(name -> ChangedCode.usesName(line, name))
                        : !declared.isEmpty() ? declared.contains(String.valueOf(Declaration.method(line)))
                        : names.stream().anyMatch(name -> SourceFile.containsWord(line, name));
                if (matters && !line.startsWith("import ") && !line.startsWith("package ")
                        && !Declaration.isComment(line)) {
                    String code = line.strip();
                    uses.add("line " + (i + 1) + ": "
                            + (code.length() <= MAX_LINE ? code : code.substring(0, MAX_LINE) + "..."));
                }
            }
            return uses;
        }
    }
}

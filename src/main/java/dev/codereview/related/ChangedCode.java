package dev.codereview.related;

import dev.codereview.pullrequest.PullRequest.Change;
import dev.codereview.pullrequest.PullRequest.ChangedFile;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * What one changed file offers to other code, and what its changed part uses. This reads names, not real syntax, so
 * that it works for incomplete code and without building the project.
 *
 * @param types      the types the file holds or held before the change
 * @param supertypes the types it extends or implements; callers often know only these
 * @param methods    the methods with changed lines
 * @param fields     the fields, constants and enum values with changed lines
 * @param broken     the methods, constructors and fields that are gone or are declared differently, so that code using
 *                   them no longer fits; a constructor has the name of its type
 * @param gone       whether the whole file is gone
 * @param used       the types that appear in or near the changed lines, with a weight
 * @param calls      the methods called in or near the changed lines
 */
record ChangedCode(SourceFile file, Set<String> types, Set<String> supertypes, Set<String> methods,
                   Set<Declaration> fields, Set<String> broken, boolean gone, Map<String, Integer> used,
                   Set<String> calls) {

    private static final int ON_CHANGED_LINE = 8;
    private static final int NEAR_CHANGED_LINE = 4;

    private static final Pattern HUNK = Pattern.compile("@@ -\\d+(?:,\\d+)? \\+(\\d+)(?:,\\d+)? @@.*");
    private static final Pattern TYPE_DECLARATION =
            Pattern.compile("\\b(?:class|interface|enum|record)\\s+([A-Z]\\w*)");
    private static final Pattern SUPERTYPES = Pattern.compile("\\b(?:extends|implements)\\s+([^{;]+)");
    private static final Pattern VARIABLE =
            Pattern.compile("\\b([A-Z]\\w*)(?:<[^;(){}]*>)?\\s+([a-z]\\w*)\\s*[;,)=]");
    private static final Pattern TYPE = Pattern.compile("\\b[A-Z]\\w*");
    private static final Pattern NAME = Pattern.compile("\\b[a-z]\\w*");
    private static final Pattern CALL = Pattern.compile("(?:\\.|::)([a-z]\\w*)");

    static ChangedCode of(ChangedFile changed, String oldText) {
        String text = changed.content() != null ? changed.content() : oldText != null ? oldText : changed.diff();
        SourceFile file = SourceFile.of(changed.path(), text);

        Set<String> types = new LinkedHashSet<>(List.of(file.type()));
        types.add(SourceFile.of(changed.previousPath(), "").type());
        changed.diff().lines().filter(line -> line.startsWith("-")).map(TYPE_DECLARATION::matcher)
                .filter(Matcher::find).forEach(match -> types.add(match.group(1)));

        Map<String, String> variables = new HashMap<>();
        VARIABLE.matcher(text).results().forEach(match -> variables.put(match.group(2), match.group(1)));

        Map<String, Integer> used = new HashMap<>();
        Set<String> calls = new HashSet<>();
        for (String line : changed.diff().lines().filter(line -> !line.startsWith("@@")).toList()) {
            int weight = isChange(line) ? ON_CHANGED_LINE : NEAR_CHANGED_LINE;
            TYPE.matcher(line).results().forEach(type -> used.merge(type.group(), weight, Math::max));
            NAME.matcher(line).results().map(name -> variables.get(name.group())).filter(type -> type != null)
                    .forEach(type -> used.merge(type, weight, Math::max));
            CALL.matcher(line).results().forEach(call -> calls.add(call.group(1)));
        }
        boolean gone = changed.change() == Change.DELETED
                || changed.change() == Change.MOVED && file.packageName() == null;
        return new ChangedCode(file, types, supertypes(text), methods(changed, text), fields(changed, text),
                broken(changed, oldText, file.type()), gone, used, calls);
    }

    /**
     * Treats an unchanged file as changed too, because it calls changed code. Only its methods that make such a call
     * count.
     */
    static ChangedCode caller(SourceFile file, Set<String> changed) {
        Set<String> methods = new LinkedHashSet<>();
        String current = null;
        for (String line : file.text().lines().toList()) {
            String declared = Declaration.method(line);
            current = declared == null ? current : declared;
            if (current != null && changed.stream().anyMatch(name -> usesName(line, name))) {
                methods.add(current);
            }
        }
        return new ChangedCode(file, Set.of(file.type()), supertypes(file.text()), methods, Set.of(), Set.of(),
                false, Map.of(), Set.of());
    }

    /** Finds the changed methods and fields that another file uses. The file is known to mention the changed type. */
    Set<String> usedBy(SourceFile user, Set<String> typeNames) {
        // Subclasses and static imports use a method without a dot in front.
        boolean bare = typeNames.stream().anyMatch(type -> user.text().contains("import static ")
                && Pattern.compile("import static [\\w.]*\\b" + type + "\\.").matcher(user.text()).find())
                || supertypes(user.text()).stream().anyMatch(typeNames::contains);
        Set<String> found = new LinkedHashSet<>();
        for (String method : methods) {
            if (Declaration.calls(user.text(), method) || bare && SourceFile.containsWord(user.text(), method)) {
                found.add(method);
            }
        }
        fields.stream().filter(field -> field.isUsedIn(user.text())).forEach(field -> found.add(field.name()));
        return found;
    }

    /** Whether a file that uses the given changed names of this type cannot stay as it is. */
    boolean breaks(SourceFile user, Collection<String> usedNames) {
        return gone || usedNames.stream().anyMatch(broken::contains) || types.stream().filter(broken::contains)
                .anyMatch(type -> user.text().contains("new " + type + "(") || user.text().contains(type + "::new")
                        || supertypes(user.text()).contains(type));
    }

    /**
     * Compares the declarations before and after the change. Only those with a removed line count, because the target
     * branch may have moved on in other places.
     */
    private static Set<String> broken(ChangedFile changed, String oldText, String type) {
        Set<String> removed = changed.diff().lines().filter(line -> line.startsWith("-"))
                .map(line -> line.substring(1)).collect(Collectors.toSet());
        List<String> before = oldText != null ? oldText.lines().toList() : side(changed.diff(), "+");
        List<String> after = changed.content() != null ? changed.content().lines().toList() : side(changed.diff(), "-");
        Set<String> kept = Member.in(after, type).stream().map(Member::signature).collect(Collectors.toSet());
        Set<String> broken = new LinkedHashSet<>();
        for (Member member : Member.in(before, type)) {
            if (!member.hidden() && member.head().stream().anyMatch(removed::contains)
                    && !kept.contains(member.signature())) {
                broken.add(member.name());
            }
        }
        Set<String> keptFields = new HashSet<>();
        fieldHeads(after, changed.path()).values().forEach(keptFields::addAll);
        fieldHeads(removed, changed.path()).forEach((name, heads) -> {
            if (!keptFields.containsAll(heads)) {
                broken.add(name);
            }
        });
        return broken;
    }

    /** The lines of a diff before or after the change, without those that start with the given sign. */
    private static List<String> side(String diff, String without) {
        return diff.lines().filter(line -> !line.startsWith("@@") && !line.startsWith(without))
                .map(line -> line.isEmpty() ? line : line.substring(1)).toList();
    }

    /** How fields are declared, by name. The value does not count. */
    private static Map<String, Set<String>> fieldHeads(Collection<String> lines, String path) {
        boolean inEnum = lines.stream().anyMatch(line -> SourceFile.containsWord(line, "enum"));
        Map<String, Set<String>> heads = new HashMap<>();
        for (String line : lines) {
            for (Declaration field : Declaration.in(line, path, inEnum)) {
                if (field.kind() == Declaration.Kind.FIELD && !field.hidden()) {
                    String head = line.substring(0, line.indexOf(field.name()));
                    boolean list = head.contains(",") || head.contains("(");
                    heads.computeIfAbsent(field.name(), name -> new HashSet<>())
                            .add((list ? "" : head.replaceAll("\\s+", "")) + " " + field.name());
                }
            }
        }
        return heads;
    }

    private static Set<String> supertypes(String text) {
        Set<String> supertypes = new LinkedHashSet<>();
        SUPERTYPES.matcher(text).results()
                .forEach(match -> TYPE.matcher(match.group(1)).results().forEach(type -> supertypes.add(type.group())));
        return supertypes;
    }

    /** Finds the method around each changed line, looking further up in the file when the diff does not show it. */
    private static Set<String> methods(ChangedFile changed, String text) {
        Set<String> methods = new LinkedHashSet<>();
        List<String> lines = text.lines().toList();
        String current = null;
        for (String line : changed.diff().lines().toList()) {
            Matcher hunk = HUNK.matcher(line);
            if (hunk.matches()) {
                current = changed.content() == null ? null : methodAbove(lines, Integer.parseInt(hunk.group(1)) - 1);
                continue;
            }
            String declared = line.isEmpty() ? null : Declaration.method(line.substring(1));
            current = declared == null ? current : declared;
            if (isChange(line) && current != null) {
                methods.add(current);
            }
        }
        return methods;
    }

    private static Set<Declaration> fields(ChangedFile changed, String text) {
        boolean inEnum = SourceFile.containsWord(text, "enum");
        Set<Declaration> fields = new LinkedHashSet<>();
        changed.diff().lines().filter(ChangedCode::isChange)
                .flatMap(line -> Declaration.in(line.substring(1), changed.path(), inEnum).stream())
                .filter(declaration -> declaration.kind() == Declaration.Kind.FIELD).forEach(fields::add);
        return fields;
    }

    /** Whether a line inside a method uses a changed method or field, not declares one. */
    static boolean usesName(String line, String name) {
        return !name.equals(Declaration.method(line)) && !Declaration.isComment(line)
                && new Declaration(name, Declaration.Kind.FIELD, false).isUsedIn(line);
    }

    private static String methodAbove(List<String> lines, int index) {
        for (int i = Math.min(index, lines.size()) - 1; i >= 0; i--) {
            String declared = Declaration.method(lines.get(i));
            if (declared != null) {
                return declared;
            }
        }
        return null;
    }

    private static boolean isChange(String line) {
        return line.startsWith("+") || line.startsWith("-");
    }
}

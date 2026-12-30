package dev.codereview.related;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A name that one line of code declares. Like the rest of this package, it reads names and not real syntax.
 *
 * @param hidden whether only its own file can use the name directly
 */
record Declaration(String name, Kind kind, boolean hidden) {

    enum Kind { TYPE, METHOD, FIELD, MESSAGE }

    private static final int MAX_LINE = 300;
    private static final int UNMISTAKABLE_METHOD = 8;
    private static final Pattern TYPE = Pattern.compile("\\b(?:class|interface|enum|record)\\s+([A-Z]\\w*)");
    private static final Pattern METHOD = Pattern.compile(
            "^\\s*(?!(?:return|new|throw|else|yield|assert|await|case)\\b)(?:@\\w+\\s+)*(?:[\\w.]+\\s+)*(?:<[^()]*>\\s+)?"
                    + "(?:[\\w.]+(?:<[^()]*>)?(?:\\[])?\\s+)+([a-z]\\w*)\\s*\\([^;]*;?\\s*$");
    private static final Pattern FIELD = Pattern.compile("^\\s*(?:@\\w+(?:\\([^)]*\\))?\\s+)*"
            + "(?:(?:public|private|protected|internal|static|final|readonly|const|volatile|transient|override|lateinit"
            + "|export|declare)\\s+)+(?:[\\w.?]+(?:<[^=;()]*>)?(?:\\[])?\\s+)*([A-Za-z_]\\w*)\\s*(?:=(?!=)|;|:|\\{\\s*get\\b)");
    private static final Pattern CONSTANT =
            Pattern.compile("^\\s*(?:[\\w.]+(?:<[^=;()]*>)?(?:\\[])?\\s+)*([A-Z][A-Z0-9_]+)\\s*=(?!=)");
    private static final Pattern ENUM_VALUE = Pattern.compile("^\\s*([A-Z][A-Z0-9_]+)\\s*(?:\\(.*|\\{.*|[,;]?)\\s*$");
    private static final Pattern ENUM_VALUES =
            Pattern.compile("^\\s*[A-Z][A-Z0-9_]*(?:\\s*,\\s*[A-Z][A-Z0-9_]*)+\\s*[,;]?\\s*$");
    private static final Pattern MESSAGE = Pattern.compile("^\\s*([\\w-]+(?:\\.[\\w-]+)+)\\s*[=:]");

    /** @param inEnum whether the file holds an enum, so that a constant on its own is one of its values */
    static List<Declaration> in(String line, String path, boolean inEnum) {
        // The patterns can be slow on very long lines, and those are not declarations.
        if (line.length() > MAX_LINE) {
            return List.of();
        }
        List<Declaration> found = new ArrayList<>();
        if (path.endsWith(".properties")) {
            add(found, MESSAGE.matcher(line), Kind.MESSAGE, false);
            return found;
        }
        if (!RelatedFinder.isSource(path) || path.endsWith(".xml") || isComment(line)) {
            return found;
        }
        boolean hidden = SourceFile.containsWord(line, "private");
        Matcher type = TYPE.matcher(line);
        if (type.find()) {
            found.add(new Declaration(type.group(1), Kind.TYPE, hidden));
            return found;
        }
        String method = method(line);
        if (method != null) {
            found.add(new Declaration(method, Kind.METHOD, hidden));
        } else if (!add(found, FIELD.matcher(line), Kind.FIELD, hidden)
                && !add(found, CONSTANT.matcher(line), Kind.FIELD, hidden) && inEnum) {
            if (ENUM_VALUES.matcher(line).matches()) {
                for (String value : line.strip().split("[\\s,;]+")) {
                    found.add(new Declaration(value, Kind.FIELD, false));
                }
            } else {
                add(found, ENUM_VALUE.matcher(line), Kind.FIELD, false);
            }
        }
        return found;
    }

    private static boolean add(List<Declaration> found, Matcher matcher, Kind kind, boolean hidden) {
        return matcher.find() && found.add(new Declaration(matcher.group(1), kind, hidden));
    }

    /** Returns the method that the line declares, or null. */
    static String method(String line) {
        if (line.length() > MAX_LINE || isComment(line)) {
            return null;
        }
        Matcher matcher = METHOD.matcher(line);
        return matcher.find() ? matcher.group(1) : null;
    }

    static boolean isComment(String line) {
        String text = line.stripLeading();
        return text.startsWith("//") || text.startsWith("*") || text.startsWith("/*");
    }

    /** Whether the name alone, without the name of its type nearby, is enough to recognize it. */
    boolean isUnmistakable() {
        return switch (kind) {
            case TYPE, MESSAGE -> true;
            case METHOD -> name.length() >= UNMISTAKABLE_METHOD;
            case FIELD -> name.indexOf('_') > 0 && name.equals(name.toUpperCase(Locale.ROOT));
        };
    }

    /** Whether code in another file uses this name. */
    boolean isUsedIn(String text) {
        if (kind == Kind.METHOD) {
            return !hidden && calls(text, name);
        }
        if (kind != Kind.FIELD) {
            return !hidden && SourceFile.containsWord(text, name);
        }
        // Lombok, records and builders make methods out of fields.
        String end = Character.toUpperCase(name.charAt(0)) + name.substring(1) + "(";
        return !hidden && SourceFile.containsWord(text, name) || text.contains("." + name + "(")
                || text.contains(".get" + end) || text.contains(".is" + end) || text.contains(".set" + end);
    }

    static boolean calls(String text, String method) {
        return text.contains("." + method + "(") || text.contains("::" + method);
    }
}

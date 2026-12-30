package dev.codereview.related;

import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A source file, seen as the type it holds.
 *
 * @param packageName null when the language has no packages, or none is declared
 * @param type        the file name without its ending, which is the type's name in most languages
 */
record SourceFile(String path, String packageName, String type, String text) {

    private static final Pattern PACKAGE = Pattern.compile("(?m)^\\s*package\\s+([\\w.]+)");
    private static final Set<String> JVM = Set.of("java", "kt", "groovy", "scala");

    static SourceFile of(String path, String text) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        int dot = name.indexOf('.');
        String type = dot < 0 ? name : name.substring(0, dot);
        Matcher matcher = PACKAGE.matcher(text);
        boolean jvm = JVM.contains(name.substring(name.lastIndexOf('.') + 1));
        return new SourceFile(path, jvm && matcher.find() ? matcher.group(1) : null, type, text);
    }

    /** Whether this file means the given type, and not another one with the same name in a different package. */
    boolean mentions(String otherPackage, String otherType) {
        if (!containsWord(text, otherType)) {
            return false;
        }
        if (otherPackage == null) {
            return true;
        }
        String fullName = otherPackage + "." + otherType;
        return otherPackage.equals(packageName) || text.contains(fullName)
                || (packageName != null && text.contains("import " + otherPackage + ".*"));
    }

    boolean isTest() {
        return path.contains("/test/") || path.startsWith("test/") || type.endsWith("Test") || type.endsWith("Tests");
    }

    static boolean containsWord(String text, String word) {
        for (int i = text.indexOf(word); i >= 0; i = text.indexOf(word, i + 1)) {
            int end = i + word.length();
            boolean startsClean = i == 0 || !Character.isJavaIdentifierPart(text.charAt(i - 1));
            boolean endsClean = end == text.length() || !Character.isJavaIdentifierPart(text.charAt(end));
            if (startsClean && endsClean) {
                return true;
            }
        }
        return false;
    }
}

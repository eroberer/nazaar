package dev.codereview.related;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * A method or constructor in a file, found by names and indentation. Line numbers start at 0.
 *
 * @param end  its last line
 * @param head the lines that declare it, without the body
 */
record Member(String name, boolean hidden, int start, int end, List<String> head) {

    private static final int MAX_HEAD = 15;

    /** @param type the type the file holds, to recognize its constructors */
    static List<Member> in(List<String> lines, String type) {
        Pattern constructor = Pattern.compile("^\\s*(?:(?:public|protected|private|record)\\s+)*" + Pattern.quote(type)
                + "\\s*\\([^;]*$");
        List<Member> members = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            String name = Declaration.method(line);
            if (name == null && line.length() <= Declaration.MAX_LINE && constructor.matcher(line).find()) {
                name = type;
            }
            if (name != null) {
                Member member = at(lines, i, name);
                members.add(member);
                i = member.end;
            }
        }
        return members;
    }

    private static Member at(List<String> lines, int start, String name) {
        boolean hidden = SourceFile.containsWord(lines.get(start), "private");
        for (int i = start; i < Math.min(lines.size(), start + MAX_HEAD); i++) {
            String line = lines.get(i).stripTrailing();
            int body = line.indexOf('{');
            if (body >= 0) {
                int end = line.indexOf('}', body) > 0 ? i : end(lines, start, i);
                return new Member(name, hidden, start, end, List.copyOf(lines.subList(start, i + 1)));
            }
            if (line.endsWith(";")) {
                return new Member(name, hidden, start, i, List.copyOf(lines.subList(start, i + 1)));
            }
        }
        return new Member(name, hidden, start, start, List.of(lines.get(start)));
    }

    /** The first closing bracket that is not further in than the declaration. */
    private static int end(List<String> lines, int start, int body) {
        int indent = indent(lines.get(start));
        for (int i = body + 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.stripLeading().startsWith("}") && indent(line) <= indent) {
                return i;
            }
        }
        return lines.size() - 1;
    }

    private static int indent(String line) {
        return line.length() - line.stripLeading().length();
    }

    /** What callers depend on, without differences in spacing. */
    String signature() {
        String text = String.join(" ", head);
        int body = text.indexOf('{');
        return (body < 0 ? text : text.substring(0, body)).replace(";", "").replaceAll("\\s+", "");
    }
}

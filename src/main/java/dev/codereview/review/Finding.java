package dev.codereview.review;

import dev.codereview.Text;
import java.util.Locale;
/**
 * One problem found in a pull request.
 *
 * @param comment    one short sentence, always visible
 * @param details    a longer explanation, shown when the user expands the finding; may be null
 * @param action     how to fix it, in a sentence or two; null when the model left it out
 * @param code       the code the finding is about; may be null
 * @param suggestion the code to use instead; may be null
 * @param skill      the project skill that the code breaks; may be null
 */
public record Finding(Category category, String file, int line, String comment, String details,
                      String action, String code, String suggestion, String skill) {

    public boolean expandable() {
        return details != null || action != null || code != null || suggestion != null;
    }

    /** The finding as a comment to paste into Bitbucket, which formats Markdown. */
    public String asComment(Locale language) {
        StringBuilder text = new StringBuilder("**" + category.label().in(language) + ":** " + comment);
        if (details != null) {
            text.append("\n\n").append(details);
        }
        if (action != null) {
            text.append("\n\n**").append(Text.of("result.action").in(language)).append("** ").append(action);
        }
        if (suggestion != null) {
            String fence = suggestion.contains("```") ? "~~~~" : "```";
            text.append("\n\n").append(Text.of("result.suggested").in(language)).append(":\n\n")
                    .append(fence).append('\n').append(suggestion).append('\n').append(fence);
        }
        return text.append("\n\n`").append(location()).append('`').toString();
    }

    /** Such as {@code OrderService.java:12}. */
    public String location() {
        return fileName() + (line > 0 ? ":" + line : "");
    }

    public String fileName() {
        return file.substring(file.lastIndexOf('/') + 1);
    }
}

package dev.codereview.bifrost;

import dev.codereview.OutgoingHttp;
import dev.codereview.review.Category;
import dev.codereview.review.Finding;
import dev.codereview.review.Overview;
import dev.codereview.review.Overview.Effort;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/** Turns the model's answers into data. Models do not always follow the requested form, so this is forgiving. */
final class ModelAnswer {

    private static final int MAX_COMMENT = 120;
    private static final int MAX_SUMMARY = 400;
    private static final int MAX_LOOK_AT = 8;

    private ModelAnswer() {
    }

    /**
     * @param overview null when the model did not write one
     * @param lookAt   the files that the model wants to read before it is sure
     */
    record Review(List<Finding> findings, Overview overview, List<String> lookAt) {
    }

    /** @param wrong the numbers of the findings that turned out wrong, with the reason */
    record SecondLook(Map<Integer, String> wrong, List<Finding> findings) {
    }

    /**
     * @param paths  the files the model was asked about; findings on other files are dropped
     * @param known  the files the model may ask for
     * @param skills the known skill names; other names are left out
     * @return empty when the answer has no readable list of findings
     */
    static Optional<Review> review(String answer, Collection<String> paths, Collection<String> known,
                                   Collection<String> skills) {
        JsonNode json = json(answer);
        if (!json.path("findings").isArray()) {
            return Optional.empty();
        }
        List<String> lookAt = new ArrayList<>();
        for (JsonNode item : json.path("lookAt")) {
            String path = path(item.isString() ? item.asString().strip() : text(item, "file"), known);
            if (path != null && known.contains(path) && !lookAt.contains(path) && lookAt.size() < MAX_LOOK_AT) {
                lookAt.add(path);
            }
        }
        return Optional.of(new Review(findings(json, paths, skills), overview(json), lookAt));
    }

    private static List<Finding> findings(JsonNode json, Collection<String> paths, Collection<String> skills) {
        List<Finding> findings = new ArrayList<>();
        for (JsonNode item : json.path("findings")) {
            String comment = text(item, "comment");
            String path = path(text(item, "file"), paths);
            if (comment != null && path != null) {
                findings.add(finding(item, comment, path, skills));
            }
        }
        return findings;
    }

    /** Reads what a pull request changes. Returns null when the answer does not say. */
    static Overview overview(String answer) {
        return overview(json(answer));
    }

    /**
     * Reads the answer to the second question.
     *
     * @param checked whether the model had findings to check, and so has to say which ones are wrong
     * @return empty when the answer is not readable
     */
    static Optional<SecondLook> secondLook(String answer, boolean checked, Collection<String> paths,
                                           Collection<String> skills) {
        JsonNode json = json(answer);
        if (!json.path(checked ? "wrong" : "findings").isArray()) {
            return Optional.empty();
        }
        Map<Integer, String> wrong = new HashMap<>();
        for (JsonNode item : json.path("wrong")) {
            wrong.put(item.path("number").asInt(item.asInt(0)), text(item, "reason"));
        }
        return Optional.of(new SecondLook(wrong, findings(json, paths, skills)));
    }

    private static JsonNode json(String answer) {
        // Some models think aloud first, and many wrap JSON in a code block.
        String text = answer.replaceAll("(?s)<think>.*?</think>", "");
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        try {
            return OutgoingHttp.JSON.readTree(start < 0 || end < start ? "{}" : text.substring(start, end + 1));
        } catch (JacksonException e) {
            return OutgoingHttp.JSON.createObjectNode();
        }
    }

    private static Overview overview(JsonNode json) {
        String summary = text(json, "summary");
        if (summary == null) {
            return null;
        }
        String effort = String.valueOf(text(json, "effort")).toUpperCase(Locale.ROOT);
        Effort known = null;
        for (Effort value : Effort.values()) {
            known = effort.contains(value.name()) ? value : known;
        }
        return new Overview(summary.length() > MAX_SUMMARY ? cut(summary, MAX_SUMMARY) : summary, known);
    }

    private static Finding finding(JsonNode item, String comment, String path, Collection<String> skills) {
        String details = text(item, "details");
        if (comment.length() > MAX_COMMENT) {
            details = details == null ? comment : comment + "\n\n" + details;
            comment = shorten(comment);
        }
        String skill = text(item, "skill");
        return new Finding(category(text(item, "category")), path, Math.max(0, item.path("line").asInt(0)), comment,
                details, text(item, "action"), text(item, "code"), text(item, "suggestion"),
                skill != null && skills.contains(skill) ? skill : null);
    }

    /** Keeps the first sentence when it is short enough, or else as many whole words as fit. */
    private static String shorten(String comment) {
        int sentence = comment.indexOf(". ");
        return sentence > 0 && sentence < MAX_COMMENT ? comment.substring(0, sentence + 1) : cut(comment, MAX_COMMENT);
    }

    /** Keeps as many whole words as fit. */
    static String cut(String text, int maxLength) {
        if (text.length() <= maxLength) {
            return text;
        }
        int space = text.lastIndexOf(' ', maxLength);
        return text.substring(0, space > 0 ? space : maxLength) + "…";
    }

    /** Accepts Turkish names too, because a small model may translate them against the instructions. */
    private static Category category(String name) {
        String key = name == null ? "" : name.toUpperCase(Locale.ROOT);
        if (key.contains("CRITICAL") || key.matches(".*KR[Iİ]T[Iİ]K.*") || key.contains("SECURITY")
                || key.contains("BUG")) {
            return Category.CRITICAL;
        }
        if (key.contains("REGRES")) {
            return Category.REGRESSION;
        }
        return key.contains("PERFORMAN") ? Category.PERFORMANCE : Category.BEST_PRACTICE;
    }

    /** Accepts a shortened path, such as only the file name, when it fits exactly one file. */
    private static String path(String given, Collection<String> paths) {
        if (given == null || paths.contains(given)) {
            return given;
        }
        List<String> matches = paths.stream().distinct().filter(path -> path.endsWith("/" + given)).toList();
        return matches.size() == 1 ? matches.get(0) : null;
    }

    private static String text(JsonNode item, String field) {
        JsonNode value = item.path(field);
        String text = value.isString() ? value.asString().strip() : "";
        return text.isEmpty() || text.equalsIgnoreCase("null") ? null : text;
    }
}

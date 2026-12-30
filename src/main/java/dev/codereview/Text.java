package dev.codereview;

import java.text.MessageFormat;
import java.util.List;
import java.util.Locale;
import java.util.ResourceBundle;
import java.util.stream.Stream;

/**
 * A sentence for the user. It gets its words only when it is shown, so that each user sees it in their own language,
 * also when it comes from a saved review.
 *
 * @param key  names the sentence in the {@code messages} files
 * @param args the names and numbers in the sentence
 * @param next a sentence that follows; may be null
 */
public record Text(String key, List<String> args, Text next) {

    private static final ResourceBundle.Control ONLY_THIS_LANGUAGE =
            ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES);

    public static Text of(String key, Object... args) {
        return new Text(key, Stream.of(args).map(String::valueOf).toList(), null);
    }

    public Text then(Text following) {
        return new Text(key, args, following);
    }

    public String in(Locale locale) {
        String pattern = ResourceBundle.getBundle("messages", locale, ONLY_THIS_LANGUAGE).getString(key);
        String sentence = new MessageFormat(pattern, locale).format(args.toArray());
        return next == null ? sentence : sentence + " " + next.in(locale);
    }

    /** For the log, which is in English. */
    @Override
    public String toString() {
        return in(Language.ENGLISH.locale());
    }
}

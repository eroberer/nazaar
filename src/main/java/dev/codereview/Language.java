package dev.codereview;

import java.util.Locale;

/** The languages a user can choose in Settings, for the page and for what the model writes. */
public enum Language {
    TURKISH("tr", "Turkish"), ENGLISH("en", "English");

    private final Locale locale;
    private final String englishName;

    Language(String code, String englishName) {
        this.locale = Locale.forLanguageTag(code);
        this.englishName = englishName;
    }

    /** Returns Turkish for anything unknown. */
    public static Language of(String code) {
        return ENGLISH.code().equals(code) ? ENGLISH : TURKISH;
    }

    public static Language of(Locale locale) {
        return of(locale.getLanguage());
    }

    public String code() {
        return locale.getLanguage();
    }

    public Locale locale() {
        return locale;
    }

    /** What the instructions for the model call this language. */
    public String englishName() {
        return englishName;
    }
}

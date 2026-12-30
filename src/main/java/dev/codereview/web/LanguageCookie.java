package dev.codereview.web;

import dev.codereview.Language;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Locale;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.util.WebUtils;

/** Reads the language that the user chose in Settings. The page sets the cookie itself, see {@code language.js}. */
@Component("localeResolver")
class LanguageCookie implements LocaleResolver {

    @Override
    public Locale resolveLocale(HttpServletRequest request) {
        var cookie = WebUtils.getCookie(request, "language");
        return Language.of(cookie == null ? null : cookie.getValue()).locale();
    }

    @Override
    public void setLocale(HttpServletRequest request, HttpServletResponse response, Locale locale) {
        throw new UnsupportedOperationException("The page sets the language.");
    }
}

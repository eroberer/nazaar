package dev.codereview;

import ch.qos.logback.classic.pattern.ThrowableHandlingConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.StackTraceElementProxy;

/**
 * Writes errors to the log as their type and where they happened, without their text. The text can quote what
 * another server sent, and that can hold a token. Only the start of the app, before any secret arrives, keeps it.
 */
public class ErrorWithoutText extends ThrowableHandlingConverter {

    private static final String START = "org.springframework.boot.SpringApplication";
    private static final int MAX_CAUSES = 10;
    private static final int MAX_FRAMES = 15;

    @Override
    public String convert(ILoggingEvent event) {
        StringBuilder text = new StringBuilder();
        IThrowableProxy error = event.getThrowableProxy();
        for (int i = 0; error != null && i < MAX_CAUSES; i++) {
            text.append(i == 0 ? "\n" : "Caused by: ").append(error.getClassName());
            if (event.getLoggerName().equals(START)) {
                text.append(": ").append(error.getMessage());
            }
            text.append('\n');
            StackTraceElementProxy[] frames = error.getStackTraceElementProxyArray();
            for (int j = 0; j < Math.min(frames.length, MAX_FRAMES); j++) {
                text.append('\t').append(frames[j].getSTEAsString()).append('\n');
            }
            error = error.getCause();
        }
        return text.toString();
    }
}

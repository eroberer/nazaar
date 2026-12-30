package dev.codereview;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import java.util.List;
import org.slf4j.Marker;

/**
 * Keeps access tokens and API keys out of the log. The web server and the libraries that send requests write whole
 * requests, with every secret in them, to their detailed logs. This filter switches those logs off, and no
 * {@code logging.level} setting can switch them on again.
 */
public class SecretGuard extends TurboFilter {

    private static final String OWN = SecretGuard.class.getPackageName();
    /** These write parts of requests even at the normal level. */
    private static final List<String> NEVER = List.of("jdk.httpclient", "jdk.internal.httpclient",
            "org.apache.tomcat.util.http.Parameters");

    @Override
    public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] params, Throwable t) {
        String name = logger.getName();
        boolean detailed = !level.isGreaterOrEqual(Level.INFO) && !name.startsWith(OWN);
        boolean denied = detailed || NEVER.stream().anyMatch(name::startsWith);
        return denied ? FilterReply.DENY : FilterReply.NEUTRAL;
    }
}

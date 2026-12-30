package dev.codereview;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;
import javax.net.ssl.SSLException;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** The connection rules shared by everything that calls another server. */
public final class OutgoingHttp {

    /** Server versions differ in which fields they send, so a missing one counts as false or 0. */
    public static final JsonMapper JSON = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    /** Redirects are not followed, so a token or key cannot reach another server. */
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private OutgoingHttp() {
    }

    /**
     * @param secret sent as a bearer token; empty means none
     * @param invalid what to tell the user when the secret has characters that cannot be sent
     */
    public static RestClient.Builder client(String secret, Text invalid, Duration readTimeout) {
        // Java would refuse such a secret too, but with an error that shows it.
        if (!secret.chars().allMatch(c -> c > ' ' && c < 127)) {
            throw new ReviewException(invalid);
        }
        JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(HTTP);
        requests.setReadTimeout(readTimeout);
        return RestClient.builder().requestFactory(requests)
                .configureMessageConverters(converters ->
                        converters.withJsonConverter(new JacksonJsonHttpMessageConverter(JSON)))
                .defaultHeaders(headers -> {
                    if (!secret.isEmpty()) {
                        headers.setBearerAuth(secret);
                    }
                });
    }

    /** What went wrong with a connection. */
    public enum Problem {
        CERTIFICATE("error.certificate"), UNREACHABLE("error.unreachable"), SLOW("error.slow"), BROKEN("error.broken");

        private final String key;

        Problem(String key) {
            this.key = key;
        }

        /** Whether the same request may well succeed right away. */
        public boolean mayPass() {
            return this == UNREACHABLE || this == BROKEN;
        }
    }

    public static Problem problem(Exception e) {
        List<Throwable> causes = Stream.iterate((Throwable) e, cause -> cause != null, Throwable::getCause).toList();
        if (causes.stream().anyMatch(SSLException.class::isInstance)) {
            return Problem.CERTIFICATE;
        }
        // Java also reports an unknown host name as a ConnectException.
        if (causes.stream().anyMatch(cause -> cause instanceof ConnectException
                || cause instanceof HttpConnectTimeoutException || cause instanceof UnknownHostException
                || cause instanceof NoRouteToHostException)) {
            return Problem.UNREACHABLE;
        }
        return causes.stream().anyMatch(HttpTimeoutException.class::isInstance) ? Problem.SLOW : Problem.BROKEN;
    }

    /** Explains why there was no answer from a server, in words for the user. */
    public static ReviewException unreachable(String server, Exception e) {
        return new ReviewException(Text.of(problem(e).key, server), e);
    }
}

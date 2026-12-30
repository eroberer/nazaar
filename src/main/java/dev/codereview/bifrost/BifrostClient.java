package dev.codereview.bifrost;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import dev.codereview.ConnectionSettings;
import dev.codereview.OutgoingHttp;
import dev.codereview.ReviewException;
import dev.codereview.Text;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/** Sends chat requests to the Bifrost gateway, which uses the OpenAI chat format for every model. */
class BifrostClient {

    private static final Logger log = LoggerFactory.getLogger(BifrostClient.class);
    /** For the list of models, which even a busy server should answer by then. */
    private static final Duration LIST_TIME = Duration.ofSeconds(60);
    /** The first wait at a usage limit. Each further one is twice as long, so together they outlast a limit per minute. */
    private static final Duration LIMIT_WAIT = Duration.ofSeconds(5);
    private static final int MAX_LIMIT_WAITS = 4;
    private static final int MAX_ERROR_LENGTH = 200;
    private static final int MAX_ERROR_BYTES = 20_000;
    private static final int MAX_MODEL_PAGES = 20;

    private final URI address;
    private final String model;
    private final String key;
    private final RestClient rest;
    private final long end;
    private final List<Duration> retryWaits;
    private final Set<InputStream> open = ConcurrentHashMap.newKeySet();
    private volatile boolean streaming = true;
    private volatile boolean stopped;

    private BifrostClient(ConnectionSettings settings, Duration answerTime, Duration timeLimit,
                          List<Duration> retryWaits) {
        this.address = address(settings.bifrostUrl());
        this.model = settings.bifrostModel();
        this.key = settings.bifrostKey();
        this.rest = OutgoingHttp.client(key, Text.of("error.bifrost.characters"), answerTime).build();
        this.end = System.nanoTime() + timeLimit.toNanos();
        this.retryWaits = retryWaits;
    }

    static BifrostClient forModels(ConnectionSettings settings) {
        return new BifrostClient(settings, LIST_TIME, LIST_TIME, List.of(Duration.ofSeconds(1)));
    }

    /**
     * @param timeLimit  for the whole review. The caller stops waiting then, so a single request may take longer.
     * @param retryWaits how long to wait before each new try after a failed connection
     */
    static BifrostClient forReview(ConnectionSettings settings, Duration timeLimit, List<Duration> retryWaits) {
        return new BifrostClient(settings, timeLimit.plusMinutes(1), timeLimit, retryWaits);
    }

    /** Ends all requests. An interrupt is not enough, because Java 17 ignores it while it reads an answer. */
    void stop() {
        stopped = true;
        open.forEach(BifrostClient::close);
    }

    /** Returns the names of all models, in alphabetical order. */
    List<String> models() {
        Set<String> names = new TreeSet<>();
        String page = null;
        for (int i = 0; i < MAX_MODEL_PAGES && (i == 0 || page != null); i++) {
            UriComponentsBuilder models = UriComponentsBuilder.fromUri(address).path("/models");
            if (page != null) {
                models.queryParam("page_token", "{page}");
            }
            URI uri = models.encode().buildAndExpand(page == null ? new Object[0] : new Object[] {page}).toUri();
            ModelPage answer = repeating(() -> page(uri));
            if (answer.data() == null) {
                throw notBifrost(null);
            }
            answer.data().stream().map(Model::id).filter(Objects::nonNull).forEach(names::add);
            page = answer.nextPageToken() == null || answer.nextPageToken().isEmpty() ? null : answer.nextPageToken();
        }
        return List.copyOf(names);
    }

    String ask(String instructions, String question) {
        if (model.isEmpty()) {
            throw new ReviewException(Text.of("error.model.missing"));
        }
        List<Message> messages = List.of(new Message("system", instructions), new Message("user", question));
        return withoutKey(repeating(() -> chat(messages)));
    }

    /**
     * Sends a request again when the connection failed, after each of the waits. At a usage limit, it also waits and
     * tries again. Both only while there is time.
     */
    private <T> T repeating(Supplier<T> request) {
        int retries = 0;
        int waits = 0;
        while (true) {
            try {
                return request.get();
            } catch (ResourceAccessException e) {
                if (stopped || Thread.currentThread().isInterrupted()) {
                    throw new ReviewException(Text.of("error.stopped"), e);
                }
                if (retries == retryWaits.size() || !OutgoingHttp.problem(e).mayPass()
                        || !isTimeFor(retryWaits.get(retries))) {
                    throw OutgoingHttp.unreachable("Bifrost", e);
                }
                Duration wait = retryWaits.get(retries++);
                log.warn("The connection to Bifrost failed. Trying again in {} seconds: {}", wait.toSeconds(), e.getMessage());
                pause(wait);
            } catch (TryLater e) {
                Duration wait = e.wait != null ? e.wait : LIMIT_WAIT.multipliedBy(1L << waits)
                        .plusMillis(ThreadLocalRandom.current().nextInt(1_000));
                if (waits == MAX_LIMIT_WAITS || !isTimeFor(wait)) {
                    throw e;
                }
                waits++;
                if (!wait.isZero()) {
                    log.warn("Bifrost is at a usage limit. Trying again in {} seconds.", wait.toSeconds());
                }
                pause(wait);
            } catch (RestClientException e) {
                throw notBifrost(e);
            }
        }
    }

    private boolean isTimeFor(Duration wait) {
        return wait.compareTo(Duration.ofNanos(end - System.nanoTime())) < 0;
    }

    private static void pause(Duration wait) {
        try {
            Thread.sleep(wait.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ReviewException(Text.of("error.stopped"), e);
        }
    }

    private ModelPage page(URI uri) {
        ModelPage answer = rest.get().uri(uri).retrieve().onStatus(status -> !status.is2xxSuccessful(),
                (sent, response) -> {
                    ReviewException failure = failure(response.getStatusCode().value(), response.getHeaders(),
                            response.getBody().readNBytes(MAX_ERROR_BYTES));
                    // Someone is looking at Settings, so an answer now is better than a list later.
                    throw failure instanceof TryLater ? new ReviewException(failure.text()) : failure;
                }).body(ModelPage.class);
        if (answer == null) {
            throw notBifrost(null);
        }
        return answer;
    }

    private String chat(List<Message> messages) {
        URI uri = UriComponentsBuilder.fromUri(address).path("/chat/completions").build(true).toUri();
        return rest.post().uri(uri).contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM, MediaType.APPLICATION_JSON)
                .body(new ChatRequest(model, messages, streaming ? true : null))
                .exchange((sent, response) -> {
                    InputStream body = response.getBody();
                    open.add(body);
                    try {
                        if (stopped) {
                            throw new ReviewException(Text.of("error.stopped"));
                        }
                        int status = response.getStatusCode().value();
                        if (status / 100 != 2) {
                            throw failure(status, response.getHeaders(), body.readNBytes(MAX_ERROR_BYTES));
                        }
                        String type = response.getHeaders().getFirst(HttpHeaders.CONTENT_TYPE);
                        return type != null && type.contains("event-stream") ? streamed(body) : whole(body);
                    } catch (JacksonException e) {
                        throw notBifrost(e);
                    } finally {
                        open.remove(body);
                        close(body);
                    }
                });
    }

    private static String whole(InputStream body) throws IOException {
        ChatAnswer answer = OutgoingHttp.JSON.readValue(body.readAllBytes(), ChatAnswer.class);
        if (answer == null || answer.choices() == null || answer.choices().isEmpty()
                || answer.choices().get(0).message() == null) {
            throw notBifrost(null);
        }
        String content = answer.choices().get(0).message().content();
        return content == null ? "" : content;
    }

    /** Joins an answer that arrives in pieces. The pieces keep the connection busy, so nothing in between closes it. */
    private String streamed(InputStream body) throws IOException {
        StringBuilder content = new StringBuilder();
        boolean answered = false;
        boolean finished = false;
        BufferedReader lines = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8));
        for (String line = lines.readLine(); line != null; line = lines.readLine()) {
            String data = line.startsWith("data:") ? line.substring("data:".length()).strip() : "";
            if (data.equals("[DONE]")) {
                finished = true;
                break;
            }
            if (data.isEmpty()) {
                continue;
            }
            JsonNode event = OutgoingHttp.JSON.readTree(data);
            if (event.path("error").isObject()) {
                int status = event.path("status_code").asInt(event.path("error").path("code").asInt(500));
                throw failure(status, new HttpHeaders(), data.getBytes(StandardCharsets.UTF_8));
            }
            JsonNode choice = event.path("choices").path(0);
            if (choice.isObject()) {
                answered = true;
                content.append(choice.path("delta").path("content").asString(""));
                finished |= !choice.path("finish_reason").asString("").isEmpty();
            }
        }
        if (!finished) {
            throw new IOException("The answer ended too early.");
        }
        if (!answered) {
            throw notBifrost(null);
        }
        return content.toString();
    }

    private static void close(InputStream body) {
        try {
            body.close();
        } catch (IOException e) {
            // There is nothing more to read anyway.
        }
    }

    private static URI address(String url) {
        String base = url.replaceAll("/+$", "").replaceAll("/v1$", "");
        try {
            URI address = URI.create(base + "/v1");
            if (address.getHost() != null && address.getUserInfo() == null && address.getScheme().matches("(?i)https?")) {
                return address;
            }
        } catch (IllegalArgumentException e) {
            // Reported below.
        }
        throw new ReviewException(Text.of("error.bifrost.address"));
    }

    private ReviewException failure(int status, HttpHeaders headers, byte[] body) {
        String text = new String(body, StandardCharsets.UTF_8);
        String reason = reason(text);
        Duration wait = retryAfter(headers);
        if (status == 401 || status == 403) {
            return new ReviewException(model.isEmpty() ? Text.of("error.bifrost.key")
                    : Text.of("error.bifrost.key.model", model));
        }
        if (status == 429) {
            return new TryLater(reason.isEmpty() ? Text.of("error.bifrost.limit")
                    : Text.of("error.bifrost.limit.reason", reason), wait);
        }
        if (status / 100 == 3) {
            return new ReviewException(Text.of("error.bifrost.moved"));
        }
        Text explained = reason.isEmpty() ? Text.of("error.bifrost.status", status)
                : Text.of("error.bifrost.reason", status, reason);
        if (streaming && (status == 400 || status == 422 || status == 501)
                && text.toLowerCase(Locale.ROOT).contains("stream")) {
            // Not every model can send its answer in pieces.
            streaming = false;
            return new TryLater(explained, Duration.ZERO);
        }
        return status == 503 && wait != null ? new TryLater(explained, wait) : new ReviewException(explained);
    }

    /** How long the server asks to wait, in seconds or until a time. Null when it does not say. */
    private static Duration retryAfter(HttpHeaders headers) {
        String value = headers.getFirst(HttpHeaders.RETRY_AFTER);
        if (value == null) {
            return null;
        }
        try {
            return value.strip().matches("\\d{1,9}") ? Duration.ofSeconds(Long.parseLong(value.strip()))
                    : Duration.ofMillis(Math.max(0, headers.getFirstDate(HttpHeaders.RETRY_AFTER) - System.currentTimeMillis()));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private String reason(String body) {
        try {
            String message = OutgoingHttp.JSON.readTree(body).path("error").path("message").asString("");
            String safe = withoutKey(message);
            return safe.length() <= MAX_ERROR_LENGTH ? safe : safe.substring(0, MAX_ERROR_LENGTH) + "…";
        } catch (JacksonException e) {
            return "";
        }
    }

    /** A careless server could send the key back. */
    private String withoutKey(String text) {
        return key.isEmpty() ? text : text.replace(key, "***");
    }

    private static ReviewException notBifrost(Exception e) {
        return new ReviewException(Text.of("error.bifrost.other"), e);
    }

    /** The same request can succeed later. */
    private static final class TryLater extends ReviewException {

        private final transient Duration wait;

        /** @param wait null when the server did not say how long */
        private TryLater(Text text, Duration wait) {
            super(text);
            this.wait = wait;
        }
    }

    record ModelPage(List<Model> data, @JsonProperty("next_page_token") String nextPageToken) {
    }

    record Model(String id) {
    }

    /** @param stream whether to send the answer in pieces; left out when null */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ChatRequest(String model, List<Message> messages, Boolean stream) {
    }

    record Message(String role, String content) {
    }

    record ChatAnswer(List<Choice> choices) {
    }

    record Choice(Message message) {
    }
}

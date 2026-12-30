package dev.codereview.bifrost;

import com.fasterxml.jackson.annotation.JsonProperty;
import dev.codereview.ConnectionSettings;
import dev.codereview.OutgoingHttp;
import dev.codereview.ReviewException;
import dev.codereview.Text;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.core.JacksonException;

/** Sends chat requests to the Bifrost gateway, which uses the OpenAI chat format for every model. */
class BifrostClient {

    /** For questions that a server can answer at once. */
    static final Duration SHORT = Duration.ofSeconds(20);
    private static final int MAX_ERROR_LENGTH = 200;
    private static final int MAX_MODEL_PAGES = 20;

    private final URI address;
    private final String model;
    private final String key;
    private final RestClient rest;

    BifrostClient(ConnectionSettings settings, Duration timeout) {
        this.address = address(settings.bifrostUrl());
        this.model = settings.bifrostModel();
        this.key = settings.bifrostKey();
        this.rest = OutgoingHttp.client(key, Text.of("error.bifrost.characters"), timeout).build();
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
            ModelPage answer = send(rest.get().uri(uri), ModelPage.class);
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
        ChatRequest request = new ChatRequest(model,
                List.of(new Message("system", instructions), new Message("user", question)));
        URI uri = UriComponentsBuilder.fromUri(address).path("/chat/completions").build(true).toUri();
        ChatAnswer answer = send(rest.post().uri(uri).contentType(MediaType.APPLICATION_JSON).body(request),
                ChatAnswer.class);
        if (answer.choices() == null || answer.choices().isEmpty() || answer.choices().get(0).message() == null) {
            throw notBifrost(null);
        }
        String content = answer.choices().get(0).message().content();
        return content == null ? "" : withoutKey(content);
    }

    private <T> T send(RestClient.RequestHeadersSpec<?> request, Class<T> type) {
        try {
            T answer = request.retrieve().onStatus(status -> !status.is2xxSuccessful(), (sent, response) -> {
                throw failure(response.getStatusCode().value(), response.getBody().readNBytes(20_000));
            }).body(type);
            if (answer == null) {
                throw notBifrost(null);
            }
            return answer;
        } catch (ResourceAccessException e) {
            throw OutgoingHttp.unreachable("Bifrost", e);
        } catch (RestClientException e) {
            throw notBifrost(e);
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

    private ReviewException failure(int status, byte[] body) throws IOException {
        if (status == 401 || status == 403) {
            return new ReviewException(model.isEmpty() ? Text.of("error.bifrost.key")
                    : Text.of("error.bifrost.key.model", model));
        }
        if (status == 429) {
            return new ReviewException(Text.of("error.bifrost.limit"));
        }
        if (status / 100 == 3) {
            return new ReviewException(Text.of("error.bifrost.moved"));
        }
        String reason = reason(new String(body, StandardCharsets.UTF_8));
        return new ReviewException(reason.isEmpty() ? Text.of("error.bifrost.status", status)
                : Text.of("error.bifrost.reason", status, reason));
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

    record ModelPage(List<Model> data, @JsonProperty("next_page_token") String nextPageToken) {
    }

    record Model(String id) {
    }

    record ChatRequest(String model, List<Message> messages) {
    }

    record Message(String role, String content) {
    }

    record ChatAnswer(List<Choice> choices) {
    }

    record Choice(Message message) {
    }
}

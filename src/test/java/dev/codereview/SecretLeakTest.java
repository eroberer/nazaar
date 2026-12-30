package dev.codereview;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Runs the whole app with marked secrets and the most detailed logging, and looks for the secrets everywhere they
 * must not be: in the log, in what the page receives, in addresses, in what the model reads, and on the disk.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {"logging.level.root=TRACE",
        "logging.level.org.apache=TRACE", "logging.level.sun=TRACE", "logging.level.jdk=TRACE",
        "logging.level.org.springframework=TRACE", "spring.mvc.log-request-details=true"})
@ExtendWith(OutputCaptureExtension.class)
class SecretLeakTest {

    private static final String TOKEN = "MARKER-bitbucket+token/1=";
    private static final String KEY = "MARKER-bifrost+key/2=";
    private static final String COMMIT = "0123456789012345678901234567890123456789";

    /** What the servers do. In each one, they also send back the secret they received, as a careless server could. */
    enum Situation {
        ALL_WELL, WRONG_TOKEN, BITBUCKET_ERROR, BITBUCKET_REDIRECT, NOT_BITBUCKET, WRONG_KEY, BIFROST_ERROR,
        BIFROST_REDIRECT, NOT_BIFROST, UNREADABLE_ANSWER
    }

    // The app may still use the folder when the test ends.
    @TempDir(cleanup = CleanupMode.NEVER)
    private static Path folder;

    private final HttpClient browser = HttpClient.newHttpClient();
    private final List<String> addressesAndBodies = new CopyOnWriteArrayList<>();
    private final List<String> otherServer = new CopyOnWriteArrayList<>();
    private Situation situation = Situation.ALL_WELL;
    private HttpServer server;
    private HttpServer other;
    private String address;
    @LocalServerPort
    private int port;

    @DynamicPropertySource
    static void copies(DynamicPropertyRegistry properties) {
        properties.add("app.repositories.folder", () -> folder.resolve("repositories").toString());
        properties.add("app.reviews.folder", () -> folder.resolve("reviews").toString());
    }

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/", this::answer);
        server.start();
        address = "http://127.0.0.1:" + server.getAddress().getPort();
        other = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        other.createContext("/", exchange -> {
            otherServer.add(exchange.getRequestHeaders().entrySet().toString());
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        other.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
        other.stop(0);
    }

    @ParameterizedTest
    @EnumSource
    void keepsSecretsInEverySituation(Situation now, CapturedOutput log) throws Exception {
        situation = now;

        String answers = send("/pull-requests", settings()) + send("/models", settings()) + send("/review", settings());

        assertThat(answers).contains(now == Situation.ALL_WELL ? "\"html\"" : "\"error\"");
        assertThat(otherServer).as("redirects are not followed").isEmpty();
        assertNoSecretIn(log, answers);
    }

    @Test
    void savesAReviewWithoutSecretsAndShowsItOnlyToUsersWhoMayReadThePullRequest(CapturedOutput log) throws Exception {
        String first = send("/review", settings());
        long asked = askedModel();
        String second = send("/review", settings());

        assertThat(first).doesNotContain("Yeniden incele");
        assertThat(second).contains("Yeniden incele", "company/model");
        assertThat(askedModel()).as("the model is not asked again").isEqualTo(asked);
        try (Stream<Path> files = Files.list(folder.resolve("reviews"))) {
            assertThat(files).isNotEmpty();
        }
        assertNoSecretIn(log, first + second);

        Map<String, String> again = settings();
        again.put("again", "true");
        assertThat(send("/review", again)).doesNotContain("Yeniden incele");
        assertThat(askedModel()).isGreaterThan(asked);

        situation = Situation.WRONG_TOKEN;
        assertThat(send("/review", settings())).contains("\"error\"").doesNotContain("\"html\"");
    }

    @Test
    void doesNotSaveAFailedReview() throws Exception {
        situation = Situation.UNREADABLE_ANSWER;
        send("/review", settings());
        situation = Situation.ALL_WELL;

        assertThat(send("/review", settings())).contains("\"html\"").doesNotContain("Yeniden incele");
    }

    @Test
    void showsTextFromBitbucketAndTheModelOnlyAsText() throws Exception {
        String answer = send("/review", settings());

        assertThat(answer).contains("&lt;img src=x onerror=title()&gt;", "&lt;img src=x onerror=model()&gt;");
        // The progress is data, which the page only shows as text.
        assertThat(answer.lines().filter(line -> line.contains("html\"") || line.contains("partial\"")))
                .isNotEmpty().noneMatch(line -> line.contains("<img"));
    }

    private long askedModel() {
        return addressesAndBodies.stream().filter(text -> text.endsWith("/chat/completions")).count();
    }

    @Test
    void keepsSecretsWhenNoServerAnswers(CapturedOutput log) throws Exception {
        server.stop(0);

        assertNoSecretIn(log, send("/pull-requests", settings()) + send("/models", settings())
                + send("/review", settings()));
    }

    @Test
    void keepsSecretsThatCannotBeSent(CapturedOutput log) throws Exception {
        Map<String, String> token = settings();
        token.put("bitbucketToken", TOKEN + "\n…");
        Map<String, String> key = settings();
        key.put("bifrostKey", KEY + "\n…");

        String answers = send("/pull-requests", token) + send("/review", token) + send("/review", key)
                + send("/models", key);

        assertThat(answers).contains("olmaması gereken karakterler");
        assertNoSecretIn(log, answers);
    }

    @Test
    void keepsSecretsThatWereTypedIntoAnAddress(CapturedOutput log) throws Exception {
        Map<String, String> bitbucket = settings();
        bitbucket.put("bitbucketUrl", address.replace("//", "//user:MARKER-bitbucket@"));
        Map<String, String> bifrost = settings();
        bifrost.put("bifrostUrl", "http://user:MARKER-bifrost@127.0.0.1:1");

        assertNoSecretIn(log, send("/pull-requests", bitbucket) + send("/review", bitbucket) + send("/review", bifrost));
    }

    @Test
    void writesErrorsWithoutTheirText(CapturedOutput log) {
        LoggerFactory.getLogger("org.apache.catalina.core").error("Failed.",
                new IllegalStateException("first MARKER", new IOException("second MARKER")));
        LoggerFactory.getLogger("org.apache.coyote").debug("MARKER");

        assertThat(log.getAll()).contains("Failed.", "java.lang.IllegalStateException", "Caused by: java.io.IOException",
                "SecretLeakTest").doesNotContain("MARKER");
    }

    private void assertNoSecretIn(CapturedOutput log, String answers) throws IOException {
        for (String secret : List.of("MARKER", URLEncoder.encode(TOKEN, StandardCharsets.UTF_8),
                URLEncoder.encode(KEY, StandardCharsets.UTF_8),
                Base64.getEncoder().encodeToString(TOKEN.getBytes(StandardCharsets.UTF_8)))) {
            assertThat(log.getAll().lines().filter(line -> line.contains(secret))).as("log").isEmpty();
            assertThat(answers).as("page").doesNotContain(secret);
            assertThat(addressesAndBodies).as("addresses and prompts").noneMatch(text -> text.contains(secret));
            try (Stream<Path> files = Files.walk(folder)) {
                for (Path file : files.filter(Files::isRegularFile).toList()) {
                    assertThat(Files.readString(file, StandardCharsets.ISO_8859_1)).as("disk").doesNotContain(secret);
                }
            }
        }
    }

    private Map<String, String> settings() {
        return new LinkedHashMap<>(Map.of("url", address + "/projects/SHOP/repos/orders/pull-requests/7",
                "bitbucketUrl", address, "bitbucketToken", TOKEN,
                "bifrostUrl", address + "/bifrost", "bifrostKey", KEY, "bifrostModel", "company/model"));
    }

    private String send(String path, Map<String, String> fields) throws Exception {
        String body = fields.entrySet().stream()
                .map(field -> field.getKey() + "=" + URLEncoder.encode(field.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return browser.send(request, HttpResponse.BodyHandlers.ofString()).body();
    }

    private void answer(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String sent = exchange.getRequestHeaders().getFirst("Authorization");
        addressesAndBodies.add(exchange.getRequestURI().toString());
        addressesAndBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        boolean bifrost = path.startsWith("/bifrost");
        String echo = "{\"error\": {\"message\": \"Refused " + sent + "\"}, \"errors\": [{\"message\": \"" + sent + "\"}]}";
        switch (situation) {
            case WRONG_TOKEN -> reply(exchange, 401, echo);
            case BITBUCKET_ERROR -> reply(exchange, 500, echo);
            case BITBUCKET_REDIRECT -> redirect(exchange);
            case NOT_BITBUCKET -> reply(exchange, 200, "{\"values\": \"" + sent + "\", \"fromRef\": \"" + sent + "\"}");
            default -> {
                if (!bifrost) {
                    bitbucket(exchange, path, sent);
                } else {
                    switch (situation) {
                        case WRONG_KEY -> reply(exchange, 401, echo);
                        case BIFROST_ERROR -> reply(exchange, 400, echo);
                        case BIFROST_REDIRECT -> redirect(exchange);
                        case NOT_BIFROST -> reply(exchange, 200, "{\"choices\": \"" + sent + "\"}");
                        case UNREADABLE_ANSWER -> reply(exchange, 200, model("I saw " + sent));
                        default -> reply(exchange, 200, path.endsWith("/models")
                                ? "{\"data\": [{\"id\": \"company/model\"}]}" : model("{\\\"summary\\\": "
                                + "\\\"<img src=x onerror=model()>\\\", \\\"findings\\\": []}"));
                    }
                }
            }
        }
    }

    private void bitbucket(HttpExchange exchange, String path, String sent) throws IOException {
        if (path.startsWith("/scm/")) {
            // Git shows such lines as the reason of a failure.
            reply(exchange, 403, "Refused " + sent);
        } else if (path.endsWith("/pull-requests/7")) {
            reply(exchange, 200, """
                    {"title": "<img src=x onerror=title()>", "fromRef": {"displayId": "x", "latestCommit": "%s", "repository":
                      {"slug": "orders", "project": {"key": "SHOP"}}}, "toRef": {"displayId": "main",
                      "latestCommit": "%s", "repository": {"slug": "orders", "project": {"key": "SHOP"}}}}"""
                    .formatted(COMMIT, COMMIT));
        } else if (path.endsWith("/diff")) {
            reply(exchange, 200, """
                    {"diffs": [{"source": null, "destination": {"toString": "A.java"}, "hunks": [{"destinationLine": 1,
                      "segments": [{"type": "ADDED", "lines": [{"line": "class A {}"}]}]}]}]}""");
        } else if (path.endsWith("/files") || path.endsWith("/dashboard/pull-requests")) {
            reply(exchange, 200, "{\"values\": [], \"isLastPage\": true}");
        } else if (path.endsWith("/archive")) {
            ByteArrayOutputStream zip = new ByteArrayOutputStream();
            try (ZipOutputStream files = new ZipOutputStream(zip)) {
                files.putNextEntry(new ZipEntry("B.java"));
                files.write("class B {}".getBytes(StandardCharsets.UTF_8));
            }
            exchange.sendResponseHeaders(200, zip.size());
            zip.writeTo(exchange.getResponseBody());
            exchange.close();
        } else {
            reply(exchange, 500, "Refused " + sent);
        }
    }

    private void redirect(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Location", "http://127.0.0.1:" + other.getAddress().getPort() + "/");
        reply(exchange, 302, "");
    }

    private static String model(String content) {
        return "{\"choices\": [{\"message\": {\"content\": \"" + content + "\"}}]}";
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}

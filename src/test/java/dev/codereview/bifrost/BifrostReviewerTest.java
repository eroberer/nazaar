package dev.codereview.bifrost;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import dev.codereview.ConnectionSettings;
import dev.codereview.Language;
import dev.codereview.OutgoingHttp;
import dev.codereview.ReviewException;
import dev.codereview.Text;
import dev.codereview.pullrequest.PullRequest;
import dev.codereview.pullrequest.PullRequest.Change;
import dev.codereview.pullrequest.PullRequest.ChangedFile;
import dev.codereview.pullrequest.PullRequest.ProjectSkill;
import dev.codereview.pullrequest.PullRequest.RelatedFile;
import dev.codereview.pullrequest.PullRequestRef;
import dev.codereview.review.Finding;
import dev.codereview.review.Overview;
import dev.codereview.review.Progress;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

class BifrostReviewerTest {

    private static final String NOTHING_FOUND = "{\"findings\": []}";

    private static final List<Duration> RETRY_WAITS = List.of(Duration.ofMillis(10), Duration.ofMillis(20), Duration.ofMillis(30));

    private static final String TWO_FINDINGS = "{\"findings\": [{\"file\": \"A.java\", \"comment\": \"First.\"}, "
            + "{\"file\": \"A.java\", \"comment\": \"Second.\"}]}";

    private final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    private final List<String> headers = new CopyOnWriteArrayList<>();
    private final List<Text> warnings = new ArrayList<>();
    private final List<Progress> progress = new ArrayList<>();
    private final List<BifrostReviewer.Review> soFar = new ArrayList<>();
    private List<RelatedFile> related = List.of();
    private Function<String, String> model = question -> NOTHING_FOUND;
    private boolean check;
    private int status = 200;
    private String errorBody = "{}";
    /** Answers in place of the usual answer when it is set. */
    private HttpHandler handler;
    private HttpServer server;
    private String address;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/v1/chat/completions", this::answer);
        server.start();
        address = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/", "/v1", "/v1/"})
    void sendsTheChangesFileAndSkills(String ending) {
        model = question -> "{\"findings\": [{\"category\": \"CRITICAL\", \"file\": \"A.java\", \"line\": 5, "
                + "\"comment\": \"Bad.\"}]}";

        List<Finding> findings = review(60_000, address + ending,
                file("A.java", "@@ -4,2 +4,2 @@\n a\n-old\n+new\n", "whole file"));

        assertThat(findings).extracting(Finding::comment).containsExactly("Bad.");
        assertThat(headers).containsExactly("Bearer secret-key");
        assertThat(requests.get(0).path("model").asString()).isEqualTo("company/model");
        assertThat(message(0, 0)).contains("Project skill \"logging\"", "Use SLF4J", "comment, details and action in Turkish")
                .doesNotContain("{language}");
        assertThat(message(0, 1)).contains("Add lookup", "    4  a\n      -old\n    5 +new\n", "whole file");
        assertThat(warnings).isEmpty();
    }

    @Test
    void splitsALargePullRequestAndLeavesNothingOut() {
        ChangedFile large = file("Large.java", "@@ -0,0 +1,400 @@\n" + "+line of code\n".repeat(400), "class Large {\n" + "    private int a;\n".repeat(1_000) + "}\n");

        review(3_000, address, large, file("Small.java", "@@ -1,0 +1,1 @@\n+small\n", null));

        assertThat(requests).hasSizeGreaterThan(3);
        String sent = String.join("", requests.stream().map(r -> r.path("messages").get(1).path("content").asString()).toList());
        assertThat(sent.split("\\+line of code", -1)).hasSize(401);
        assertThat(sent).contains("+small", "  400 +line of code");
        assertThat(warnings).singleElement().asString().contains("only the changed lines", "Large.java");
    }

    @Test
    void sendsOnlyTheLinesOfRelatedFilesWhenNothingIsSuspicious() {
        related = List.of(relatedFile("First.java", "A.java", "first text", false),
                relatedFile("Other.java", "Z.java", "other text", false));

        BifrostReviewer.Review review = reviewAll(small("A.java"));

        assertThat(requests).hasSize(1);
        assertThat(message(0, 1)).contains("- First.java (Uses A)\n    line 3: a.run();")
                .doesNotContain("first text", "Other.java");
        assertThat(review.related()).isEmpty();
        assertThat(review.complete()).isTrue();
    }

    @Test
    void opensTheFilesThatTheModelAsksFor() {
        related = List.of(relatedFile("shop/First.java", "A.java", "first text", false),
                relatedFile("shop/Second.java", "A.java", "second text", false));
        model = question -> question.contains("=== Second look ===")
                ? "{\"wrong\": [], \"findings\": [{\"file\": \"A.java\", \"line\": 1, \"comment\": \"Breaks First.\"}]}"
                : "{\"findings\": [], \"lookAt\": [{\"file\": \"First.java\"}, {\"file\": \"Unknown.java\"}]}";

        BifrostReviewer.Review review = reviewAll(small("A.java"), small("B.java"));

        assertThat(requests).hasSize(2);
        assertThat(message(1, 1)).contains("=== File: A.java", "first text")
                .doesNotContain("=== File: B.java", "second text", "Check these findings");
        assertThat(review.findings()).extracting(Finding::comment).containsExactly("Breaks First.");
        assertThat(review.related()).extracting(RelatedFile::path).containsExactly("shop/First.java");
        assertThat(review.complete()).isTrue();
        assertThat(warnings).isEmpty();
    }

    @Test
    void opensFilesThatNoLongerFitWithoutBeingAsked() {
        related = List.of(relatedFile("Huge.java", "A.java", "x".repeat(60_000), true),
                relatedFile("Broken.java", "A.java", "broken text", true));

        BifrostReviewer.Review review = reviewAll(small("A.java"));

        assertThat(requests).hasSize(2);
        assertThat(message(1, 1)).contains("broken text").doesNotContain("Huge.java");
        assertThat(review.related()).extracting(RelatedFile::path).containsExactly("Broken.java");
    }

    @Test
    void checksFindingsAndOpensFilesInTheSameRequest() {
        check = true;
        related = List.of(relatedFile("Broken.java", "A.java", "broken text", true));
        model = question -> question.contains("Check these findings")
                ? "{\"wrong\": [{\"number\": 1}], \"findings\": [{\"file\": \"A.java\", \"comment\": \"First.\"}, "
                + "{\"file\": \"A.java\", \"comment\": \"Third.\"}]}" : TWO_FINDINGS;

        BifrostReviewer.Review review = reviewAll(small("A.java"));

        assertThat(requests).hasSize(2);
        assertThat(review.findings()).extracting(Finding::comment).containsExactly("Second.", "Third.");
        assertThat(review.removed()).hasSize(1);
    }

    @Test
    void opensAWholeChangedFileWhenTheModelAsks() {
        String content = "class A {\n" + "    // filler\n".repeat(500) + "    private int last;\n}\n";
        model = question -> question.contains("=== Second look ===") ? NOTHING_FOUND
                : "{\"findings\": [], \"lookAt\": [\"A.java\"]}";

        reviewAll(file("A.java", "@@ -2,0 +2,1 @@\n+    // filler\n", content));

        assertThat(message(0, 1)).contains("  502      private int last;").hasSizeLessThan(2_000);
        assertThat(message(1, 1)).contains("The whole new file: A.java", content);
    }

    private static RelatedFile relatedFile(String path, String changed, String text, boolean atRisk) {
        return new RelatedFile(path, Text.of("related.uses", "A"), text, Set.of(changed), List.of("line 3: a.run();"), atRisk);
    }

    private static final String CODES = "class ErrorCodes {\n    static final String LIMIT_EXCEEDED = \"E7\";\n}\n";
    private static final String SERVICE = "class OrderService {\n    void check() {\n"
            + "        throw new ShopException(ErrorCodes.LIMIT_EXCEEDED);\n    }\n}\n";
    private static final ChangedFile CODES_CHANGE = file("shop/ErrorCodes.java",
            "@@ -1,2 +1,3 @@\n class ErrorCodes {\n+    static final String LIMIT_EXCEEDED = \"E7\";\n }\n", CODES);
    private static final ChangedFile SERVICE_CHANGE = file("shop/OrderService.java", "@@ -2,2 +2,3 @@\n     void check() {\n"
            + "+        throw new ShopException(ErrorCodes.LIMIT_EXCEEDED);\n     }\n", SERVICE);
    private static final String USE = "- LIMIT_EXCEEDED (shop/ErrorCodes.java line 2) is used in\n"
            + "    shop/OrderService.java line 3: throw new ShopException(ErrorCodes.LIMIT_EXCEEDED);";

    @Test
    void tellsWhereANewConstantIsUsed() {
        review(60_000, address, CODES_CHANGE, small("Between.java"), SERVICE_CHANGE);

        assertThat(requests).hasSize(1);
        assertThat(message(0, 0)).contains("never report that something is unused");
        assertThat(message(0, 1)).contains(USE).doesNotContain("Other files that this pull request also changes");
        assertThat(message(0, 1).indexOf("=== File: shop/OrderService.java"))
                .isLessThan(message(0, 1).indexOf("=== File: Between.java"));
    }

    @Test
    void showsTheOtherChangedClassWhenThePullRequestIsSplit() {
        String filler = "    private int filler;\n".repeat(420);
        ChangedFile codes = file(CODES_CHANGE.path(), CODES_CHANGE.diff(), CODES + filler);
        ChangedFile service = file(SERVICE_CHANGE.path(), SERVICE_CHANGE.diff(), SERVICE + filler);
        check = true;
        model = question -> question.contains("Check these findings") ? "{\"wrong\": []}"
                : "{\"findings\": [{\"file\": \"shop/ErrorCodes.java\", \"comment\": \"Unused.\"}]}";

        review(30_000, address, codes, service);

        List<String> questions = requests.stream().map(r -> r.path("messages").get(1).path("content").asString())
                .filter(question -> question.contains("=== File: shop/ErrorCodes.java")).toList();
        assertThat(questions).hasSize(2).allSatisfy(question -> assertThat(question)
                .doesNotContain("=== File: shop/OrderService.java").contains(USE));
        assertThat(questions.get(0)).contains("Also changed, but reviewed separately: shop/OrderService.java",
                "    3 +        throw new ShopException(ErrorCodes.LIMIT_EXCEEDED);");
        assertThat(requests).allSatisfy(request -> assertThat(
                request.path("messages").get(0).path("content").asString().length()
                        + request.path("messages").get(1).path("content").asString().length()).isLessThanOrEqualTo(30_000));
    }

    @Test
    void usesLongSkillsAndNamesOnlyThoseThatDoNotFit() {
        List<ProjectSkill> skills = List.of(new ProjectSkill("long", "L".repeat(100_000)),
                new ProjectSkill("huge", "H".repeat(100_000)), new ProjectSkill("short", "S".repeat(100)));

        new BifrostReviewer(300_000, 80_000, 3, Duration.ofSeconds(20), check, RETRY_WAITS).review(pullRequest(small("A.java")),
                skills, Language.TURKISH, settings(address), warnings, progress::add, soFar::add);

        assertThat(message(0, 0)).contains("Project skill \"long\"", "Project skill \"short\"");
        assertThat(warnings).singleElement().asString().contains("too long to use: huge.");
    }

    @Test
    void asksOnceMoreWhenTheAnswerIsNotJson() {
        model = question -> question.contains("Answer only with the JSON") ? NOTHING_FOUND : "Looks good!";

        assertThat(review(60_000, address, small("A.java"))).isEmpty();
        assertThat(requests).hasSize(2);
    }

    @Test
    void removesFindingsThatTheCheckFindsWrong() {
        check = true;
        model = question -> question.contains("Check these findings")
                ? "{\"wrong\": [{\"number\": 1, \"reason\": \"Already handled.\"}]}" : TWO_FINDINGS;

        BifrostReviewer.Review review = reviewAll(small("A.java"));

        assertThat(review.findings()).extracting(Finding::comment).containsExactly("Second.");
        assertThat(review.removed()).singleElement().satisfies(removed -> {
            assertThat(removed.finding().comment()).isEqualTo("First.");
            assertThat(removed.reason()).isEqualTo("Already handled.");
        });
        assertThat(message(1, 1)).contains("=== File: A.java", "\"number\":2", "Second.");
        assertThat(progress).containsExactly(Progress.waitingForModel(0, 1), Progress.checkingFindings(),
                Progress.waitingForModel(1, 1));
        assertThat(soFar.get(0).findings()).hasSize(2).containsExactlyInAnyOrderElementsOf(soFar.get(0).unchecked());
        assertThat(review.unchecked()).isEmpty();
        assertThat(warnings).isEmpty();
    }

    @Test
    void doesNotCheckWhenNothingWasFoundOrTheCheckIsOff() {
        check = true;
        reviewAll(small("A.java"));
        check = false;
        model = question -> TWO_FINDINGS;
        reviewAll(small("A.java"));

        assertThat(requests).hasSize(2);
    }

    @Test
    void keepsTheFindingsWhenTheCheckFails() {
        check = true;
        model = question -> question.contains("Check these findings") ? "They look fine." : TWO_FINDINGS;

        assertThat(reviewAll(small("A.java")).findings()).hasSize(2);
        assertThat(warnings).singleElement().asString().contains("not checked a second time: A.java");
    }

    @Test
    void keepsTheFindingsWhenTheCheckTakesTooLong() {
        check = true;
        model = question -> {
            if (question.contains("Check these findings")) {
                pause();
            }
            return TWO_FINDINGS;
        };

        assertThat(new BifrostReviewer(60_000, 20_000, 3, Duration.ofSeconds(2), check, RETRY_WAITS).review(pullRequest(small("A.java")),
                List.of(), Language.TURKISH, settings(address), warnings, progress::add, soFar::add).findings()).hasSize(2);
        assertThat(warnings).singleElement().asString().contains("not checked a second time");
    }

    @Test
    void joinsTheSummariesOfAllParts() {
        model = question -> question.contains("=== File: A.java") ? "{\"summary\": \"Adds A.\", \"effort\": \"HIGH\", \"findings\": []}"
                : question.contains("=== File: B.java") ? "{\"summary\": \"Adds B.\", \"effort\": \"LOW\", \"findings\": []}"
                : "{\"summary\": \"Adds A and B.\"}";
        assertThat(overviewOfTwoParts()).isEqualTo(new Overview("Adds A and B.", Overview.Effort.HIGH));

        Function<String, String> parts = model;
        model = question -> question.contains(".java") ? parts.apply(question) : "?";
        assertThat(overviewOfTwoParts()).isEqualTo(new Overview("Adds A. Adds B.", Overview.Effort.HIGH));
    }

    private Overview overviewOfTwoParts() {
        return new BifrostReviewer(300, 20_000, 3, Duration.ofSeconds(20), check, RETRY_WAITS).review(
                pullRequest(small("A.java"), small("B.java")), List.of(), Language.TURKISH, settings(address), warnings, progress::add, soFar::add)
                .overview();
    }

    private BifrostReviewer.Review reviewAll(ChangedFile... files) {
        return new BifrostReviewer(60_000, 20_000, 3, Duration.ofSeconds(20), check, RETRY_WAITS)
                .review(pullRequest(files), List.of(), Language.TURKISH, settings(address), warnings, progress::add, soFar::add);
    }

    private static void pause() {
        try {
            Thread.sleep(5_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void neverReportsAnUnreadableAnswerAsNoProblems() {
        model = question -> "Looks good!";

        assertThatThrownBy(() -> review(60_000, address, small("A.java"))).isInstanceOf(ReviewException.class)
                .hasMessageContaining("expected form");
    }

    @Test
    void keepsTheOtherPartsWhenOneFails() {
        model = question -> question.contains("=== File: Bad.java") ? "?" : "{\"findings\": [{\"file\": \"Good.java\", "
                + "\"comment\": \"Found.\"}]}";

        List<Finding> findings = review(300, address, small("Good.java"), small("Bad.java"));

        assertThat(findings).hasSize(1);
        assertThat(warnings).anyMatch(warning -> warning.toString().startsWith("Not reviewed: Bad.java."));
        assertThat(progress).containsExactly(Progress.waitingForModel(0, 2), Progress.waitingForModel(1, 2),
                Progress.waitingForModel(2, 2));
    }

    @ParameterizedTest
    @CsvSource({"401, API key", "429, usage limit", "302, another address", "400, model not found: ***"})
    void explainsRefusedRequestsWithoutTheKey(int code, String message) {
        status = code;
        errorBody = "{\"error\": {\"message\": \"model not found: secret-key\"}}";

        assertThatThrownBy(() -> review(60_000, address, small("A.java"))).isInstanceOf(ReviewException.class)
                .hasMessageContaining(message).hasMessageNotContaining("secret-key");
    }

    @Test
    void joinsAnAnswerThatArrivesInPieces() {
        handler = exchange -> stream(exchange, true, "{\"findings\": [{\"file\": \"A.java\", ", "\"comment\": \"Şu sec",
                "ret-key.\"}]}");

        assertThat(review(60_000, address, small("A.java"))).extracting(Finding::comment).containsExactly("Şu ***.");
        assertThat(requests.get(0).path("stream").asBoolean()).isTrue();
    }

    @Test
    void asksForTheWholeAnswerWhenTheModelCannotSendPieces() {
        handler = exchange -> {
            if (requests.get(requests.size() - 1).has("stream")) {
                reply(exchange, 400, "{\"error\": {\"message\": \"Streaming is not supported\"}}");
            } else {
                stream(exchange, true, NOTHING_FOUND);
            }
        };

        assertThat(review(60_000, address, small("A.java"))).isEmpty();
        assertThat(requests).hasSize(2);
    }

    @Test
    void sendsARequestAgainWhenTheConnectionBreaks() {
        handler = exchange -> stream(exchange, requests.size() > 3, NOTHING_FOUND);

        assertThat(review(60_000, address, small("A.java"))).isEmpty();
        assertThat(requests).hasSize(4);

        handler = exchange -> stream(exchange, false, NOTHING_FOUND);
        assertThatThrownBy(() -> review(60_000, address, small("A.java"))).isInstanceOf(ReviewException.class)
                .hasMessageContaining("was cut");
        assertThat(requests).hasSize(8);
    }

    @Test
    void waitsAtAUsageLimitAsLongAsTheServerAsks() {
        handler = exchange -> {
            if (requests.size() == 1) {
                exchange.getResponseHeaders().set("Retry-After", "1");
                reply(exchange, 429, "{}");
            } else {
                stream(exchange, true, NOTHING_FOUND);
            }
        };
        long start = System.nanoTime();

        assertThat(review(60_000, address, small("A.java"))).isEmpty();
        assertThat(requests).hasSize(2);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThan(Duration.ofMillis(950));
    }

    @Test
    void explainsAnErrorInTheMiddleOfAnAnswer() {
        handler = exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write("data: {\"error\": {\"message\": \"out of memory\"}}\n\n".getBytes(StandardCharsets.UTF_8));
            exchange.close();
        };

        assertThatThrownBy(() -> review(60_000, address, small("A.java"))).hasMessageContaining("(500): out of memory");
    }

    @Test
    void saysThatTheServerCannotBeReached() {
        server.stop(0);

        assertThatThrownBy(() -> review(60_000, address, small("A.java"))).hasMessageContaining("Could not reach Bifrost");
    }

    @Test
    void stopsAnAnswerThatIsStillArriving() throws Exception {
        CountDownLatch stopped = new CountDownLatch(1);
        handler = exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            try {
                for (int i = 0; i < 100; i++) {
                    exchange.getResponseBody().write(piece("x").getBytes(StandardCharsets.UTF_8));
                    exchange.getResponseBody().flush();
                    Thread.sleep(50);
                }
            } catch (IOException | InterruptedException e) {
                stopped.countDown();
            }
        };

        assertThatThrownBy(() -> reviewWithin(Duration.ofMillis(500))).hasMessageContaining("did not finish within");
        assertThat(stopped.await(3, TimeUnit.SECONDS)).isTrue();
    }

    private void reviewWithin(Duration timeLimit) {
        new BifrostReviewer(60_000, 20_000, 3, timeLimit, check, RETRY_WAITS).review(pullRequest(small("A.java")), List.of(),
                Language.TURKISH, settings(address), warnings, progress::add, soFar::add);
    }

    private static String piece(String content) {
        return "data: " + OutgoingHttp.JSON.writeValueAsString(
                Map.of("choices", List.of(Map.of("delta", Map.of("content", content))))) + "\n\n";
    }

    private static void stream(HttpExchange exchange, boolean complete, String... pieces) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, 0);
        String body = ": hello\n\n" + Stream.of(pieces).map(BifrostReviewerTest::piece).collect(Collectors.joining())
                + (complete ? "data: [DONE]\n\n" : "");
        exchange.getResponseBody().write(body.getBytes(StandardCharsets.UTF_8));
        exchange.close();
    }

    private static void reply(HttpExchange exchange, int code, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(code, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    @Test
    void listsTheModelsOfAllPages() {
        server.createContext("/v1/models", exchange -> {
            String page = exchange.getRequestURI().getRawQuery();
            byte[] body = (page == null ? "{\"data\": [{\"id\": \"b/two\"}, {\"id\": \"a/one\"}], \"next_page_token\": \"x&y\"}"
                    : page.equals("page_token=x%26y") ? "{\"data\": [{\"id\": \"c/three\"}]}" : "{}")
                    .getBytes(StandardCharsets.UTF_8);
            headers.add(exchange.getRequestHeaders().getFirst("Authorization"));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });

        assertThat(new BifrostModels().list(settings(address + "/v1"))).containsExactly("a/one", "b/two", "c/three");
        assertThat(headers).containsExactly("Bearer secret-key", "Bearer secret-key");
    }

    @Test
    void stopsWaitingAtTheTimeLimit() {
        model = question -> {
            pause();
            return NOTHING_FOUND;
        };

        // Several times, because stopping the request must never win the race and look like a lost connection.
        for (int i = 0; i < 15; i++) {
            assertThatThrownBy(() -> reviewWithin(Duration.ofMillis(100))).isInstanceOf(ReviewException.class)
                    .hasMessageContaining("did not finish within");
        }
    }

    private List<Finding> review(int maxLength, String url, ChangedFile... files) {
        List<ProjectSkill> skills = maxLength < 1_000 ? List.of() : List.of(new ProjectSkill("logging", "Use SLF4J"));
        return new BifrostReviewer(maxLength, 20_000, 3, Duration.ofSeconds(20), check, RETRY_WAITS)
                .review(pullRequest(files), skills, Language.TURKISH, settings(url), warnings, progress::add, soFar::add).findings();
    }

    private PullRequest pullRequest(ChangedFile... files) {
        PullRequestRef ref = PullRequestRef.parse("https://git.example.com/projects/SHOP/repos/orders/pull-requests/7");
        return new PullRequest(ref, "Add lookup", "", "Ayşe", "x", "main", List.of(files), List.of(), List.of(), related,
                List.of(), true);
    }

    private static ConnectionSettings settings(String url) {
        return new ConnectionSettings("", "", url, "secret-key", "company/model");
    }

    private static ChangedFile small(String path) {
        return file(path, "@@ -1,0 +1,1 @@\n+code\n", null);
    }

    private static ChangedFile file(String path, String diff, String content) {
        return new ChangedFile(path, path, Change.CHANGED, diff, content);
    }

    private String message(int request, int index) {
        return requests.get(request).path("messages").get(index).path("content").asString();
    }

    private void answer(HttpExchange exchange) throws IOException {
        JsonNode request = OutgoingHttp.JSON.readTree(exchange.getRequestBody().readAllBytes());
        requests.add(request);
        headers.add(exchange.getRequestHeaders().getFirst("Authorization"));
        if (handler != null) {
            handler.handle(exchange);
            return;
        }
        // Longer than any review, so that nothing waits for it.
        exchange.getResponseHeaders().set("Retry-After", "3600");
        String body = status != 200 ? errorBody : OutgoingHttp.JSON.writeValueAsString(Map.of("choices", List.of(
                Map.of("message", Map.of("role", "assistant", "content",
                        model.apply(request.path("messages").get(1).path("content").asString()))))));
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}

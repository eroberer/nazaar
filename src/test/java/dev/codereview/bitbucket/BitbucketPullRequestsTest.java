package dev.codereview.bitbucket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.codereview.ConnectionSettings;
import dev.codereview.ReviewException;
import dev.codereview.Text;
import dev.codereview.pullrequest.OpenPullRequests;
import dev.codereview.pullrequest.PullRequest;
import dev.codereview.pullrequest.PullRequest.Change;
import dev.codereview.pullrequest.PullRequest.ChangedFile;
import dev.codereview.pullrequest.PullRequest.ProjectSkill;
import dev.codereview.pullrequest.PullRequest.RelatedFile;
import dev.codereview.pullrequest.PullRequestRef;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class BitbucketPullRequestsTest {

    private static final String REPOSITORY = "/bitbucket/rest/api/1.0/projects/SHOP/repos/orders";

    private static final SkippedFiles SKIP = new SkippedFiles(List.of("**/package-lock.json", " **/generated/** "));

    private final Map<String, String> answers = new ConcurrentHashMap<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final RepositoryCache cache = new RepositoryCache();
    private GitRepositories git = new GitRepositories("", Duration.ofDays(30));
    private int status = 200;
    private final AtomicInteger archives = new AtomicInteger();
    private byte[] archive;
    private HttpServer server;
    private String address;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/", this::answer);
        server.start();
        address = "http://127.0.0.1:" + server.getAddress().getPort() + "/bitbucket";

        answers.put(REPOSITORY + "/pull-requests/7", """
                {"title": "Add lookup", "author": {"user": {"displayName": "Ayşe"}}, "extra": 1,
                 "fromRef": {"displayId": "feature/x", "latestCommit": "aaa",
                             "repository": {"slug": "orders-fork", "project": {"key": "~ayse"}}},
                 "toRef": {"displayId": "main", "latestCommit": "bbb",
                           "repository": {"slug": "orders", "project": {"key": "SHOP"}}}}""");
        answers.put(REPOSITORY + "/pull-requests/7/diff?contextLines=10&withComments=false", """
                {"truncated": false, "diffs": [
                  {"source": {"toString": "src/A b.java"}, "destination": {"toString": "src/A b.java"}, "hunks": [
                    {"sourceLine": 1, "sourceSpan": 2, "destinationLine": 1, "destinationSpan": 2, "segments": [
                      {"type": "CONTEXT", "lines": [{"line": "class A {"}]},
                      {"type": "REMOVED", "lines": [{"line": "  int a;"}]},
                      {"type": "ADDED", "lines": [{"line": "  int b;"}]}]}]},
                  {"source": null, "destination": {"toString": "logo.png"}, "binary": true},
                  {"source": {"toString": "old.txt"}, "destination": null, "hunks": [
                    {"sourceLine": 1, "sourceSpan": 1, "destinationLine": 0, "destinationSpan": 0, "segments": [
                      {"type": "REMOVED", "lines": [{"line": "bye"}]}]}]}]}""");
        answers.put("/bitbucket/rest/api/1.0/projects/~ayse/repos/orders-fork/raw/src/A%20b.java?at=aaa",
                "class A {\n  int b;\n");
        answers.put(REPOSITORY + "/files?at=bbb&start=0&limit=1000",
                "{\"values\": [\"SKILL.md\", \"src/NOT-SKILL.md\"], \"isLastPage\": false, \"nextPageStart\": 2}");
        answers.put(REPOSITORY + "/files?at=bbb&start=2&limit=1000",
                "{\"values\": [\"skills/logging/SKILL.md\"], \"isLastPage\": true, \"nextPageStart\": null}");
        archive = zip(Map.of("src/User.java", "class User { A b; }", "src/Other.java", "class Other {}",
                "src/A b.java", "class A { User old; }", "notes.txt", "A b",
                "SKILL.md", "General rules", "skills/logging/SKILL.md", "Logging rules"));
        answers.put(REPOSITORY + "/raw/SKILL.md?at=bbb", "General rules");
        answers.put(REPOSITORY + "/raw/skills/logging/SKILL.md?at=bbb", "Logging rules");
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void readsThePullRequestItsFilesAndTheSkillsOfTheTargetBranch() {
        PullRequest pullRequest = load(address);

        assertThat(pullRequest.title()).isEqualTo("Add lookup");
        assertThat(pullRequest.author()).isEqualTo("Ayşe");
        assertThat(pullRequest.files()).containsExactly(
                new ChangedFile("src/A b.java", "src/A b.java", Change.CHANGED,
                        "@@ -1,2 +1,2 @@\n class A {\n-  int a;\n+  int b;\n", "class A {\n  int b;\n"),
                new ChangedFile("logo.png", "logo.png", Change.ADDED, "", null),
                new ChangedFile("old.txt", "old.txt", Change.DELETED, "@@ -1,1 +0,0 @@\n-bye\n", null));
        assertThat(pullRequest.skills()).containsExactly(
                new ProjectSkill("orders", "General rules"), new ProjectSkill("logging", "Logging rules"));
        assertThat(pullRequest.warnings()).isEmpty();
        assertThat(requests).isNotEmpty().allMatch(request -> request.equals("GET Bearer secret-token"));
    }

    @Test
    void readsARepositoryOnceButAlwaysAsksWhetherTheUserMayReadIt() {
        PullRequest first = load(address);
        int firstRequests = requests.size();
        PullRequest second = load(address);

        assertThat(second.related()).isEqualTo(first.related()).isNotEmpty();
        assertThat(second.skills()).isEqualTo(first.skills()).isNotEmpty();
        assertThat(requests.size() - firstRequests).as("pull request, changes, one file").isEqualTo(3);

        status = 401;
        assertThatThrownBy(() -> load(address)).isInstanceOf(ReviewException.class);
    }

    @Test
    void sharesOneDownloadBetweenReviewsThatStartTogether() {
        List<PullRequest> loaded = IntStream.range(0, 5).mapToObj(i -> CompletableFuture.supplyAsync(() -> load(address),
                task -> new Thread(task).start())).toList().stream().map(CompletableFuture::join).toList();

        assertThat(loaded).allMatch(pullRequest -> pullRequest.related().size() == 1
                && pullRequest.skills().size() == 2);
        assertThat(archives).hasValue(1);
    }

    @Test
    void leavesOutFilesThatAreNotWorthAReview() {
        answers.computeIfPresent(REPOSITORY + "/pull-requests/7/diff?contextLines=10&withComments=false",
                (path, diff) -> diff.replace("logo.png", "package-lock.json").replace("old.txt", "a/generated/B.java"));

        PullRequest pullRequest = load(address);

        assertThat(pullRequest.files()).extracting(ChangedFile::path).containsExactly("src/A b.java");
        assertThat(pullRequest.skipped()).containsExactly("package-lock.json", "a/generated/B.java");
    }

    @Test
    void linksToTheLineInTheViewOfTheChanges() {
        PullRequest pullRequest = load(address);
        String changes = address + "/projects/SHOP/repos/orders/pull-requests/7/diff#";

        assertThat(pullRequest.link("src/A b.java", 2)).isEqualTo(changes + "src/A%20b.java?t=2");
        assertThat(pullRequest.link("src/A b.java", 1)).isEqualTo(changes + "src/A%20b.java?f=1");
        assertThat(pullRequest.link("src/A b.java", 0)).isEqualTo(changes + "src/A%20b.java");
        assertThat(pullRequest.link("src/A b.java", 99)).isEqualTo(changes + "src/A%20b.java");
    }

    @Test
    void saysWhenOnlyPartOfAFileWasRead() {
        answers.keySet().removeIf(path -> path.contains("orders-fork"));

        assertThat(load(address).warnings()).extracting(Text::toString)
                .containsExactly("Only the changed lines of src/A b.java were read, not the whole file.");
    }

    @Test
    void listsOpenPullRequestsWithTheLatestChangeFirst() {
        long now = System.currentTimeMillis();
        String more = IntStream.rangeClosed(3, 12).mapToObj(id -> listed(id, "SHOP", now - id * 1_000L, 0))
                .collect(Collectors.joining(","));
        page(0, null, listed(1, "SHOP", now - 1_000, 0), listed(2, "~ayse", now, now), more);
        BitbucketPullRequests bitbucket = new BitbucketPullRequests(SKIP, cache, git);

        OpenPullRequests first = bitbucket.listOpen(0, settings(address));
        OpenPullRequests second = bitbucket.listOpen(10, settings(address));

        assertThat(first.values()).hasSize(10).extracting(item -> item.ref().url()).startsWith(
                address + "/users/ayse/repos/orders/pull-requests/2",
                address + "/projects/SHOP/repos/orders/pull-requests/1");
        assertThat(first.values().get(0).updated()).isEqualTo(Instant.ofEpochMilli(now));
        assertThat(first.next()).isEqualTo(10);
        assertThat(second.values()).extracting(item -> item.ref().id()).containsExactly(11L, 12L);
        assertThat(second.next()).isNull();
        assertThat(bitbucket.listOpen(50, settings(address)).next()).isNull();
    }

    @Test
    void listsAnOldPullRequestOnlyWhenItChangedInTheLastWeek() {
        long now = System.currentTimeMillis();
        long day = Duration.ofDays(1).toMillis();
        // Sorted by the day of opening, so the old one that changed today comes after one to leave out.
        page(0, 100, listed(1, "SHOP", now - 6 * day, now - 5 * day), listed(2, "SHOP", now - 9 * day, now - 8 * day));
        page(100, null, listed(3, "SHOP", now - 30 * day, now), listed(4, "SHOP", now - 40 * day, 0));

        OpenPullRequests page = new BitbucketPullRequests(SKIP, cache, git).listOpen(0, settings(address));

        assertThat(page.values()).extracting(item -> item.ref().id()).containsExactly(3L, 1L);
        assertThat(page.next()).isNull();
    }

    private void page(int start, Integer next, String... values) {
        answers.put("/bitbucket/rest/api/1.0/dashboard/pull-requests?state=OPEN&order=NEWEST&start=" + start + "&limit=100",
                "{\"values\": [" + String.join(",", values) + "], \"isLastPage\": " + (next == null)
                        + ", \"nextPageStart\": " + next + "}");
    }

    private static String listed(int id, String project, long created, long updated) {
        return """
                {"id": %d, "title": "Change %d", "createdDate": %d, "updatedDate": %d,
                 "author": {"user": {"displayName": "Ayşe"}},
                 "toRef": {"repository": {"slug": "orders", "project": {"key": "%s"}}}}"""
                .formatted(id, id, created, updated, project);
    }

    @Test
    void readsRelatedFilesFromTheTargetBranch() {
        assertThat(load(address).related()).extracting(RelatedFile::path, file -> file.reason().toString())
                .containsExactly(tuple("src/User.java", "Uses A b"));
    }

    @Test
    void reviewsWithoutRelatedFilesWhenTheyCannotBeRead() {
        archive = null;

        PullRequest pullRequest = load(address);

        assertThat(pullRequest.files()).hasSize(3);
        assertThat(pullRequest.related()).isEmpty();
        assertThat(pullRequest.skills()).extracting(ProjectSkill::name).containsExactly("orders", "logging");
        assertThat(pullRequest.warnings()).singleElement().asString().startsWith("Related files could not be read");
    }

    @Test
    void sendsNothingWhenTheLinkIsOnAnotherServer() {
        assertThatThrownBy(() -> load("https://git.example.com")).isInstanceOf(ReviewException.class)
                .hasMessageContaining("not on the Bitbucket address in Settings");
        assertThat(requests).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"401, access token", "404, could not find", "302, another address", "500, error (500)"})
    void explainsRefusedRequests(int code, String message) {
        status = code;

        assertThatThrownBy(() -> load(address)).isInstanceOf(ReviewException.class).hasMessageContaining(message);
        assertThat(requests).as("redirects are not followed").hasSize(1);
    }

    @Test
    void explainsAnAnswerThatIsNotFromBitbucket() {
        answers.put(REPOSITORY + "/pull-requests/7", "<html>Sign in</html>");

        assertThatThrownBy(() -> load(address)).isInstanceOf(ReviewException.class)
                .hasMessageContaining("did not look like Bitbucket");
    }

    @Test
    void explainsAnUnreachableServer() {
        server.stop(0);

        assertThatThrownBy(() -> load(address)).isInstanceOf(ReviewException.class)
                .hasMessageContaining("Could not reach Bitbucket");
    }

    private PullRequest load(String settingsAddress) {
        PullRequestRef ref = PullRequestRef.parse(address + "/projects/SHOP/repos/orders/pull-requests/7");
        return load(new BitbucketPullRequests(SKIP, cache, git), ref, settings(settingsAddress));
    }

    private static PullRequest load(BitbucketPullRequests bitbucket, PullRequestRef ref, ConnectionSettings settings) {
        return bitbucket.load(bitbucket.find(ref, settings), settings, progress -> { });
    }

    private static ConnectionSettings settings(String url) {
        return new ConnectionSettings(url, "secret-token", "", "", "");
    }

    private void answer(HttpExchange exchange) throws IOException {
        if (exchange.getRequestURI().getPath().endsWith("/archive")) {
            archives.incrementAndGet();
        }
        requests.add(exchange.getRequestMethod() + " " + exchange.getRequestHeaders().getFirst("Authorization"));
        String address = exchange.getRequestURI().toString();
        if (status == 200 && archive != null && address.equals(REPOSITORY + "/archive?at=bbb&format=zip")) {
            exchange.sendResponseHeaders(200, archive.length);
            exchange.getResponseBody().write(archive);
            exchange.close();
            return;
        }
        String body = answers.get(address);
        int code = status != 200 ? status : body == null ? 404 : 200;
        byte[] bytes = (code == 200 ? body : "{}").getBytes(StandardCharsets.UTF_8);
        if (code == 302) {
            exchange.getResponseHeaders().set("Location", this.address + "/login");
        }
        String type = code == 200 && body.startsWith("<") ? "text/html" : "application/json;charset=UTF-8";
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(code, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static byte[] zip(Map<String, String> files) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (Map.Entry<String, String> file : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));
                zip.write(file.getValue().getBytes(StandardCharsets.UTF_8));
            }
        }
        return bytes.toByteArray();
    }
}

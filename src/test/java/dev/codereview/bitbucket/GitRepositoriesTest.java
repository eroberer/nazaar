package dev.codereview.bitbucket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.codereview.bitbucket.RepositoryCache.Key;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.transport.PacketLineOut;
import org.eclipse.jgit.transport.RefAdvertiser;
import org.eclipse.jgit.transport.UploadPack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

class GitRepositoriesTest {

    // JGit measures the disk in the background and may still write there when a test ends.
    @TempDir(cleanup = CleanupMode.NEVER)
    private Path temp;
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private Git origin;
    private HttpServer server;
    private String address;
    private String redirect;
    private GitRepositories git;

    @BeforeEach
    void start() throws Exception {
        git = new GitRepositories(temp.resolve("copies").toString(), Duration.ofDays(30));
        origin = Git.init().setDirectory(temp.resolve("origin").toFile()).setInitialBranch("main").call();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/scm/shop/orders.git", this::answer);
        server.start();
        address = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
        origin.close();
    }

    @Test
    void downloadsOnceAndThenFetchesOnlyNewCommits() throws Exception {
        String first = commit("src/A.java", "class A {}");
        assertThat(git.isNew(key(first))).isTrue();

        assertThat(read(first)).containsExactly("src/A.java");
        assertThat(git.isNew(key(first))).isFalse();
        int afterFirst = requests.size();
        assertThat(read(first)).containsExactly("src/A.java");
        assertThat(requests).as("the commit is already here").hasSize(afterFirst);

        String second = commit("src/B.java", "class B {}");
        assertThat(read(second)).containsExactlyInAnyOrder("src/A.java", "src/B.java");
        assertThat(read(first)).as("older commits stay readable").containsExactly("src/A.java");
    }

    @Test
    void sendsTheTokenButNeverStoresIt() throws Exception {
        read(commit("src/A.java", "class A {}"));

        assertThat(requests).isNotEmpty().allMatch(header -> header.equals("Bearer secret-token"));
        try (Stream<Path> files = Files.walk(temp.resolve("copies"))) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                assertThat(Files.readString(file, StandardCharsets.ISO_8859_1)).doesNotContain("secret-token");
            }
        }
    }

    @Test
    void doesNotFollowRedirects() throws Exception {
        String commit = commit("src/A.java", "class A {}");
        redirect = address.replace("127.0.0.1", "localhost") + "/scm/shop/orders.git/info/refs?service=git-upload-pack";

        assertThatThrownBy(() -> read(commit)).isInstanceOf(IOException.class);
        assertThat(requests).hasSize(1);
    }

    @Test
    void deletesOnlyItsOwnUnusedCopies() throws Exception {
        read(commit("src/A.java", "class A {}"));
        Path copies = temp.resolve("copies");
        Path other = Files.createDirectory(copies.resolve("something-else"));
        try (Stream<Path> found = Files.list(copies)) {
            for (Path copy : found.filter(path -> !path.equals(other)).toList()) {
                Files.setLastModifiedTime(copy.resolve("nazaar-last-used"),
                        FileTime.from(Instant.now().minus(Duration.ofDays(31))));
            }
        }

        git.deleteUnused();

        try (Stream<Path> left = Files.list(copies)) {
            assertThat(left).containsExactly(other);
        }
    }

    private Iterable<String> read(String commit) throws IOException {
        return git.read(key(commit), "refs/heads/main", "secret-token", path -> path.endsWith(".java")).files().keySet();
    }

    private Key key(String commit) {
        return new Key(address, "SHOP", "orders", commit);
    }

    private String commit(String path, String text) throws Exception {
        Path file = origin.getRepository().getWorkTree().toPath().resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
        origin.add().addFilepattern(".").call();
        PersonIdent author = new PersonIdent("Test", "test@example.com");
        return origin.commit().setMessage("Change").setAuthor(author).setCommitter(author).setSign(false).call().name();
    }

    /** Answers like Bitbucket's git address. */
    private void answer(HttpExchange exchange) throws IOException {
        requests.add(exchange.getRequestHeaders().getFirst("Authorization"));
        if (redirect != null) {
            exchange.getResponseHeaders().set("Location", redirect);
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
            return;
        }
        UploadPack upload = new UploadPack(origin.getRepository());
        upload.setBiDirectionalPipe(false);
        boolean advertise = exchange.getRequestMethod().equals("GET");
        exchange.getResponseHeaders().set("Content-Type",
                "application/x-git-upload-pack-" + (advertise ? "advertisement" : "result"));
        exchange.sendResponseHeaders(200, 0);
        if (advertise) {
            PacketLineOut out = new PacketLineOut(exchange.getResponseBody());
            out.writeString("# service=git-upload-pack\n");
            out.end();
            upload.sendAdvertisedRefs(new RefAdvertiser.PacketLineOutRefAdvertiser(out));
        } else {
            boolean zipped = "gzip".equals(exchange.getRequestHeaders().getFirst("Content-Encoding"));
            upload.upload(zipped ? new GZIPInputStream(exchange.getRequestBody()) : exchange.getRequestBody(),
                    exchange.getResponseBody(), null);
        }
        exchange.close();
    }
}

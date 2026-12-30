package dev.codereview.bitbucket;

import dev.codereview.ConnectionSettings;
import dev.codereview.OutgoingHttp;
import dev.codereview.ReviewException;
import dev.codereview.Text;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Predicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Sends read requests to one Bitbucket server. Every request goes to the address from Settings, so the access
 * token cannot reach another server.
 */
class BitbucketClient {

    private static final int MAX_FILE_BYTES = 400_000;
    static final int MAX_SOURCE_BYTES = 80_000_000;
    private static final Duration MAX_SOURCE_TIME = Duration.ofSeconds(45);

    private final String server;
    private final RestClient rest;

    BitbucketClient(String server, ConnectionSettings settings) {
        this.server = server;
        this.rest = OutgoingHttp.client(settings.bitbucketToken(), Text.of("error.bitbucket.characters"), Duration.ofSeconds(60))
                .defaultStatusHandler(status -> !status.is2xxSuccessful(), (request, response) -> {
                    throw failure(response.getStatusCode());
                })
                .build();
    }

    /** Starts an API address in a repository, such as {@code .../projects/KEY/repos/name/files}. */
    UriComponentsBuilder repository(String projectKey, String repository, String... path) {
        return UriComponentsBuilder.fromUriString(server).path("/rest/api/1.0")
                .pathSegment("projects", projectKey, "repos", repository)
                .pathSegment(path);
    }

    /** Starts the address of the open pull requests that involve the owner of the access token. */
    UriComponentsBuilder openPullRequests() {
        return UriComponentsBuilder.fromUriString(server).path("/rest/api/1.0/dashboard/pull-requests")
                .queryParam("state", "OPEN");
    }

    <T> T getJson(UriComponentsBuilder address, Class<T> type) {
        try {
            T body = rest.get().uri(uri(address)).retrieve().body(type);
            if (body == null) {
                throw notBitbucket(null);
            }
            return body;
        } catch (ResourceAccessException e) {
            throw OutgoingHttp.unreachable("Bitbucket", e);
        } catch (RestClientException e) {
            throw notBitbucket(e);
        }
    }

    /** Reads a text file. Returns null when it does not exist, is binary, or is too large. */
    String getText(UriComponentsBuilder address) {
        try {
            return rest.get().uri(uri(address)).exchange((request, response) -> {
                HttpStatusCode status = response.getStatusCode();
                if (status.value() == 404) {
                    return null;
                }
                if (!status.is2xxSuccessful()) {
                    throw failure(status);
                }
                return readText(response.getBody());
            });
        } catch (ResourceAccessException e) {
            throw OutgoingHttp.unreachable("Bitbucket", e);
        }
    }

    /**
     * @param files    the files by path, with null for a file that is binary or too large
     * @param complete whether everything was read before the size or time limit
     */
    record Sources(Map<String, String> files, boolean complete) {
    }

    /** Reads the wanted text files of a zip archive into memory. Nothing is written to disk. */
    Sources getSources(UriComponentsBuilder address, Predicate<String> wanted) {
        try {
            return rest.get().uri(uri(address)).exchange((request, response) -> {
                if (!response.getStatusCode().is2xxSuccessful()) {
                    throw failure(response.getStatusCode());
                }
                return readZip(response.getBody(), wanted);
            });
        } catch (ResourceAccessException e) {
            throw OutgoingHttp.unreachable("Bitbucket", e);
        }
    }

    private static Sources readZip(InputStream body, Predicate<String> wanted) throws IOException {
        Map<String, String> files = new HashMap<>();
        long deadline = System.nanoTime() + MAX_SOURCE_TIME.toNanos();
        long size = 0;
        // Not closed on purpose: closing would first read the rest of an archive that is too large.
        ZipInputStream zip = new ZipInputStream(body);
        for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
            if (size > MAX_SOURCE_BYTES || System.nanoTime() > deadline) {
                return new Sources(files, false);
            }
            if (!entry.isDirectory() && wanted.test(entry.getName())) {
                String text = readText(zip);
                files.put(entry.getName(), text);
                size += text == null ? 0 : text.length();
            }
        }
        return new Sources(files, true);
    }

    /** Returns null for a file that is binary or too large. */
    static String readText(InputStream body) throws IOException {
        byte[] bytes = body.readNBytes(MAX_FILE_BYTES + 1);
        for (byte b : bytes) {
            if (b == 0) {
                return null;
            }
        }
        return bytes.length > MAX_FILE_BYTES ? null : new String(bytes, StandardCharsets.UTF_8);
    }

    private static URI uri(UriComponentsBuilder address) {
        return address.build().encode().toUri();
    }

    private static ReviewException failure(HttpStatusCode status) {
        return new ReviewException(switch (status.value()) {
            case 401 -> Text.of("error.bitbucket.token");
            case 403, 404 -> Text.of("error.bitbucket.missing");
            case 429 -> Text.of("error.bitbucket.limit");
            default -> status.is3xxRedirection() ? Text.of("error.bitbucket.moved")
                    : Text.of("error.bitbucket.status", status.value());
        });
    }

    private static ReviewException notBitbucket(Exception e) {
        return new ReviewException(Text.of("error.bitbucket.other"), e);
    }
}

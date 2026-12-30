package dev.codereview.bitbucket;

import dev.codereview.SafeName;
import dev.codereview.bitbucket.BitbucketClient.Sources;
import dev.codereview.bitbucket.RepositoryCache.Key;
import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.Config;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.StoredConfig;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.storage.file.FileBasedConfig;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.TagOpt;
import org.eclipse.jgit.transport.TransportHttp;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.eclipse.jgit.util.FS;
import org.eclipse.jgit.util.SystemReader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;

/**
 * Keeps copies of repositories on this computer. The first use downloads the newest state of a branch without its
 * history, and later uses fetch only what changed since. It never sends anything to Bitbucket, and files are read
 * directly from the copy, so nothing has to be checked out.
 */
@Component
class GitRepositories {

    private static final Logger log = LoggerFactory.getLogger(GitRepositories.class);
    private static final int TIMEOUT_SECONDS = 60;
    /** Each fetch adds a pack. Starting over after this many keeps the copy small and fast. */
    private static final int MAX_PACKS = 50;
    /** Marks a folder as made by this app, and its time tells when the copy was last used. */
    private static final String LAST_USED = "nazaar-last-used";

    static {
        SystemReader.setInstance(new IndependentOfThisComputer(SystemReader.getInstance()));
        // Otherwise the first use waits a few seconds while git measures how exact the disk's clock is.
        FS.FileStoreAttributes.setBackground(true);
    }

    private final Path folder;
    private final Duration keep;
    private final Map<Path, ReentrantLock> locks = new ConcurrentHashMap<>();

    GitRepositories(@Value("${app.repositories.folder}") String folder,
                    @Value("${app.repositories.keep}") Duration keep) {
        this.folder = folder.isBlank() ? null : Path.of(folder.strip());
        this.keep = keep;
    }

    /** Whether copies may be kept on this computer, and git knows the commit's name. */
    boolean canRead(Key key) {
        return folder != null && ObjectId.isId(key.commit());
    }

    /** Whether the repository has to be downloaded first. */
    boolean isNew(Key key) {
        return canRead(key) && !Files.exists(copy(key).resolve(LAST_USED));
    }

    /**
     * Reads the wanted text files of a commit.
     *
     * @param branch the full name of a branch that has the commit as its newest one
     * @throws IOException when git cannot be used; there are other ways to read the files
     */
    Sources read(Key key, String branch, String token, Predicate<String> wanted) throws IOException {
        deleteUnused();
        Path copy = copy(key);
        ReentrantLock lock = locks.computeIfAbsent(copy, path -> new ReentrantLock());
        lock.lock();
        try {
            if (packs(copy) > MAX_PACKS) {
                FileSystemUtils.deleteRecursively(copy);
            }
            try (Repository repository = open(copy)) {
                ObjectId commit = ObjectId.fromString(key.commit());
                if (!repository.getObjectDatabase().has(commit)) {
                    fetch(repository, address(key), branch, token);
                }
                if (!repository.getObjectDatabase().has(commit)) {
                    throw new IOException("The branch has a newer commit by now.");
                }
                markAsUsed(copy);
                return read(repository, commit, wanted);
            }
        } catch (GitAPIException e) {
            // The server writes part of the message, and could repeat the token in it. The cause would show it too.
            String message = String.valueOf(e.getMessage());
            throw new IOException(token.isEmpty() ? message : message.replace(token, "***"));
        } finally {
            lock.unlock();
        }
    }

    private static Repository open(Path copy) throws IOException, GitAPIException {
        if (Files.exists(copy.resolve("HEAD"))) {
            return withoutCleanup(new FileRepositoryBuilder().setGitDir(copy.toFile()).setBare().build());
        }
        Files.createDirectories(copy.getParent());
        Repository repository = Git.init().setBare(true).setGitDir(copy.toFile()).call().getRepository();
        StoredConfig config = repository.getConfig();
        // The token must not reach another server.
        config.setString("http", null, "followRedirects", "false");
        config.save();
        return withoutCleanup(repository);
    }

    /** Git would clean up in the background, outside the lock. {@link #MAX_PACKS} already keeps the copy small. */
    private static Repository withoutCleanup(Repository repository) {
        repository.getConfig().setInt("gc", null, "auto", 0);
        repository.getConfig().setBoolean("gc", null, "autoDetach", false);
        return repository;
    }

    /** The token goes along only with this request. It is not written to the copy. */
    private static void fetch(Repository repository, String address, String branch, String token)
            throws GitAPIException {
        new Git(repository).fetch().setRemote(address).setRefSpecs(new RefSpec("+" + branch + ":" + branch))
                .setDepth(1).setTagOpt(TagOpt.NO_TAGS).setTimeout(TIMEOUT_SECONDS)
                .setTransportConfigCallback(transport -> {
                    if (transport instanceof TransportHttp http && !token.isEmpty()) {
                        http.setAdditionalHeaders(Map.of("Authorization", "Bearer " + token));
                    }
                }).call();
    }

    private static Sources read(Repository repository, ObjectId commit, Predicate<String> wanted) throws IOException {
        Map<String, String> files = new HashMap<>();
        long size = 0;
        try (ObjectReader reader = repository.newObjectReader(); RevWalk commits = new RevWalk(reader);
                TreeWalk tree = new TreeWalk(reader)) {
            tree.addTree(commits.parseCommit(commit).getTree());
            tree.setRecursive(true);
            while (tree.next()) {
                boolean file = (tree.getRawMode(0) & FileMode.TYPE_MASK) == FileMode.TYPE_FILE;
                if (!file || !wanted.test(tree.getPathString())) {
                    continue;
                }
                if (size > BitbucketClient.MAX_SOURCE_BYTES) {
                    return new Sources(files, false);
                }
                String text = BitbucketClient.readText(reader.open(tree.getObjectId(0)).openStream());
                files.put(tree.getPathString(), text);
                size += text == null ? 0 : text.length();
            }
        }
        return new Sources(files, true);
    }

    private static String address(Key key) {
        return key.server() + "/scm/" + key.projectKey().toLowerCase(Locale.ROOT) + "/" + key.repository() + ".git";
    }

    /** The hash keeps repositories with the same name apart, and makes any name safe as a folder. */
    private Path copy(Key key) {
        return folder.resolve(key.repository() + "-" + SafeName.of(address(key)) + ".git");
    }

    private static long packs(Path copy) throws IOException {
        Path packs = copy.resolve("objects/pack");
        if (!Files.isDirectory(packs)) {
            return 0;
        }
        try (Stream<Path> files = Files.list(packs)) {
            return files.filter(file -> file.toString().endsWith(".pack")).count();
        }
    }

    private static void markAsUsed(Path copy) throws IOException {
        Path marker = copy.resolve(LAST_USED);
        if (!Files.exists(marker)) {
            Files.createFile(marker);
        }
        Files.setLastModifiedTime(marker, FileTime.from(Instant.now()));
    }

    /** Deletes only folders that this app made. */
    @PostConstruct
    void deleteUnused() {
        if (folder == null || !Files.isDirectory(folder)) {
            return;
        }
        FileTime oldest = FileTime.from(Instant.now().minus(keep));
        try (Stream<Path> copies = Files.list(folder)) {
            for (Path copy : copies.toList()) {
                Path marker = copy.resolve(LAST_USED);
                ReentrantLock lock = locks.computeIfAbsent(copy, path -> new ReentrantLock());
                if (Files.exists(marker) && Files.getLastModifiedTime(marker).compareTo(oldest) < 0 && lock.tryLock()) {
                    try {
                        FileSystemUtils.deleteRecursively(copy);
                        log.info("Deleted the unused copy {}.", copy.getFileName());
                    } finally {
                        lock.unlock();
                    }
                }
            }
        } catch (IOException e) {
            log.warn("Unused copies of repositories could not be deleted.", e);
        }
    }

    /**
     * Keeps git settings of the computer's user out, because they could send requests to another address or add
     * other passwords.
     */
    private static final class IndependentOfThisComputer extends SystemReader.Delegate {

        private IndependentOfThisComputer(SystemReader reader) {
            super(reader);
        }

        @Override
        public FileBasedConfig openUserConfig(Config parent, FS fs) {
            return new Nothing(parent, fs);
        }

        @Override
        public FileBasedConfig openSystemConfig(Config parent, FS fs) {
            return new Nothing(parent, fs);
        }

        @Override
        public FileBasedConfig openJGitConfig(Config parent, FS fs) {
            return new Nothing(parent, fs);
        }
    }

    private static final class Nothing extends FileBasedConfig {

        private Nothing(Config parent, FS fs) {
            super(parent, null, fs);
        }

        @Override
        public void load() {
            // There is nothing to load.
        }

        @Override
        public void save() {
            // Nor to save.
        }

        @Override
        public boolean isOutdated() {
            return false;
        }
    }
}

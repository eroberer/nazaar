package dev.codereview.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.codereview.Language;
import dev.codereview.ReviewException;
import dev.codereview.Text;
import dev.codereview.pullrequest.PullRequestRef;
import dev.codereview.pullrequest.SamplePullRequest;
import dev.codereview.review.SharedReviews.Key;
import dev.codereview.review.SharedReviews.Watcher;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(20)
class SharedReviewsTest {

    private static final PullRequestRef REF =
            PullRequestRef.parse("https://git.example.com/projects/SHOP/repos/orders/pull-requests/7");
    private static final Key KEY = new Key(REF, "abc", Language.TURKISH);
    private static final ReviewResult RESULT = ReviewResult.sample(SamplePullRequest.create(REF), List.of(), null);

    private final SharedReviews reviews = new SharedReviews(1);
    private final ExecutorService users = Executors.newCachedThreadPool();
    private final AtomicInteger started = new AtomicInteger();
    private final CountDownLatch running = new CountDownLatch(1);
    private final CountDownLatch finish = new CountDownLatch(1);
    private final CountDownLatch stopped = new CountDownLatch(1);
    private final List<Progress> second = new CopyOnWriteArrayList<>();

    @AfterEach
    void stop() {
        users.shutdownNow();
        reviews.stop();
    }

    @Test
    void runsOnceForUsersWhoAskAtTheSameTime() throws Exception {
        Future<ReviewResult> first = ask(progress -> { }, this::work);
        running.await();
        Future<ReviewResult> other = ask(second::add, this::work);
        waitForSecond();
        finish.countDown();

        assertThat(first.get()).isSameAs(RESULT);
        assertThat(other.get()).isSameAs(RESULT);
        assertThat(started).hasValue(1);
        assertThat(second).as("sees at once where the review is").contains(Progress.waitingForModel(0, 1));
    }

    @Test
    void goesOnWhenOnlyOneOfTheUsersCancels() throws Exception {
        Future<ReviewResult> first = ask(progress -> { }, this::work);
        running.await();
        Future<ReviewResult> other = ask(second::add, this::work);
        waitForSecond();

        first.cancel(true);
        assertThat(stopped.await(300, TimeUnit.MILLISECONDS)).isFalse();
        finish.countDown();

        assertThat(other.get()).isSameAs(RESULT);
    }

    @Test
    void stopsWhenTheLastUserCancels() throws Exception {
        Future<ReviewResult> only = ask(progress -> { }, this::work);
        running.await();

        only.cancel(true);

        assertThat(stopped.await(5, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void triesAgainWithTheOwnSettingsWhenItFailedForAnotherUser() throws Exception {
        Future<ReviewResult> first = ask(progress -> { }, watcher -> {
            work(watcher);
            throw new ReviewException(Text.of("error.bifrost.key"));
        });
        running.await();
        Future<ReviewResult> other = ask(second::add, watcher -> RESULT);
        waitForSecond();
        finish.countDown();

        assertThatThrownBy(first::get).hasRootCauseMessage("Bifrost did not accept the API key. Check it in Settings.");
        assertThat(other.get()).isSameAs(RESULT);
    }

    @Test
    void tellsANewcomerTheTitleThatWasSentEarlier() throws Exception {
        Future<ReviewResult> first = ask(progress -> { }, watcher -> {
            watcher.progress().accept(Progress.reading("Add export"));
            return work(watcher);
        });
        running.await();
        ask(second::add, this::work);
        waitForSecond();
        finish.countDown();

        first.get();
        assertThat(second.get(0).title()).isEqualTo("Add export");
        assertThat(second.get(0).step()).isEqualTo(Progress.Step.MODEL);
    }

    @Test
    void letsOtherReviewsWaitForTheirTurnAndRefusesTooMany() throws Exception {
        Future<ReviewResult> first = ask(progress -> { }, this::work);
        running.await();
        List<Future<ReviewResult>> waiting = new java.util.ArrayList<>();
        for (int i = 0; i < 50; i++) {
            waiting.add(ask(new Key(REF, "commit" + i, Language.TURKISH), second::add, this::work));
        }
        while (second.size() < 50) {
            Thread.sleep(5);
        }

        assertThat(second).allMatch(progress -> progress.step() == Progress.Step.QUEUED);
        assertThat(started).hasValue(1);
        assertThatThrownBy(ask(new Key(REF, "one more", Language.TURKISH), progress -> { }, this::work)::get)
                .hasMessageContaining("Too many reviews");
        assertThat(waiting.remove(0).cancel(true)).isTrue();
        finish.countDown();
        first.get();
        for (Future<ReviewResult> review : waiting) {
            assertThat(review.get()).isSameAs(RESULT);
        }
    }

    private Future<ReviewResult> ask(Key key, Consumer<Progress> progress, Function<Watcher, ReviewResult> work) {
        return users.submit(() -> reviews.get(key, new Watcher(progress, result -> { }), work));
    }

    private Future<ReviewResult> ask(Consumer<Progress> progress,
                                     Function<Watcher, ReviewResult> work) {
        return users.submit(() -> reviews.get(KEY, new Watcher(progress, result -> { }), work));
    }

    private void waitForSecond() throws InterruptedException {
        while (second.isEmpty()) {
            Thread.sleep(5);
        }
    }

    private ReviewResult work(Watcher watcher) {
        started.incrementAndGet();
        watcher.progress().accept(Progress.waitingForModel(0, 1));
        running.countDown();
        try {
            finish.await();
        } catch (InterruptedException e) {
            stopped.countDown();
            throw new ReviewException(Text.of("error.stopped"), e);
        }
        return RESULT;
    }
}

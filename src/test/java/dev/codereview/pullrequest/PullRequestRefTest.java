package dev.codereview.pullrequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.codereview.ReviewException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class PullRequestRefTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "https://git.example.com/projects/SHOP/repos/orders/pull-requests/7",
            "https://GIT.example.com:443/projects/SHOP/repos/orders/pull-requests/7/overview",
            "  https://git.example.com/projects/SHOP/repos/orders/pull-requests/7/diff?w=1#src/A.java  "})
    void readsProjectLinks(String url) {
        assertThat(PullRequestRef.parse(url))
                .isEqualTo(new PullRequestRef("https://git.example.com", "SHOP", "orders", 7));
    }

    @Test
    void keepsThePortAndPathOfTheServer() {
        PullRequestRef ref = PullRequestRef.parse(
                "https://git.example.com:8443/bitbucket/projects/SHOP/repos/orders/pull-requests/7");
        assertThat(ref.server()).isEqualTo("https://git.example.com:8443/bitbucket")
                .isEqualTo(PullRequestRef.normalizeServer("https://Git.example.com:8443/bitbucket/"));
    }

    @Test
    void readsPersonalRepositoryLinks() {
        assertThat(PullRequestRef.parse("https://git.example.com/users/ayse/repos/demo/pull-requests/1").projectKey())
                .isEqualTo("~ayse");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "not a link",
            "mailto:someone@example.com",
            "ftp://git.example.com/projects/SHOP/repos/orders/pull-requests/42",
            "https://user:secret@git.example.com/projects/SHOP/repos/orders/pull-requests/42",
            "https://git.example.com/projects/SHOP/repos/orders",
            "https://git.example.com/projects/SHOP/repos/orders/pull-requests/",
            "https://git.example.com/projects/SHOP/repos/orders/pull-requests/42abc",
            "https://github.com/team/shop/pull/42"})
    void rejectsOtherLinks(String url) {
        assertThatThrownBy(() -> PullRequestRef.parse(url)).isInstanceOf(ReviewException.class);
    }
}

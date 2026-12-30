package dev.codereview.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.xpath;

import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {"app.defaults.bitbucket-url=https://git.example.com",
        "app.repositories.folder=", "app.reviews.folder="})
@AutoConfigureMockMvc
class ReviewPageTest {

    private static final String LINK = "https://git.example.com/projects/SHOP/repos/orders/pull-requests/42";

    @Autowired
    private MockMvc mvc;

    @Test
    void showsTheForm() throws Exception {
        mvc.perform(get("/").cookie(new Cookie("language", "en"))).andExpect(status().isOk())
                .andExpect(content().string(containsString("Bitbucket pull request link")))
                .andExpect(xpath("//title").string("Nazaar"))
                .andExpect(xpath("//input[@id='bitbucket-url']/@data-default").string("https://git.example.com"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "tr", "de", "\"<script>"})
    void isTurkishUnlessTheUserChoseEnglish(String language) throws Exception {
        mvc.perform(get("/").cookie(new Cookie("language", language))).andExpect(status().isOk())
                .andExpect(xpath("/html/@lang").string("tr"))
                .andExpect(xpath("//h2[@id='settings-title']").string("Ayarlar"));

        String answer = mvc.perform(post("/review").param("url", LINK)).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(answer).contains("Örnek sonuç.", "Kargoya verilmiş siparişler artık iptal edilebiliyor.",
                "class=\\\"category critical\\\">Kritik<", "**Kritik:** Sipariş id’si üzerinden SQL injection.",
                "Önerilen:", "Ne yapmalı?", "İnceleme eforu: düşük");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/SHOP/orders/42", "/~ayse/my.repo/7"})
    void opensThePageForASharedLink(String path) throws Exception {
        mvc.perform(get(path)).andExpect(status().isOk()).andExpect(xpath("//p[@id='share']/@data-home").string("/"))
                .andExpect(xpath("//form[@id='review-form']/@action").string("/review"));
        mvc.perform(get("/SHOP/orders/latest")).andExpect(status().isNotFound());
    }

    @Test
    void showsTheVersionAndTheTerms() throws Exception {
        mvc.perform(get("/")).andExpect(status().isOk())
                .andExpect(xpath("//span[@id='version']").string(matchesPattern("Sürüm \\d+\\.\\d+\\.\\d+")))
                .andExpect(xpath("//button[@id='terms']").string("Kullanım sözleşmesi"))
                .andExpect(xpath("count(//dialog[@id='terms-dialog']//li/p[string-length(.) > 50])").number(7.0));
    }

    @Test
    void keepsTheListOfReadFilesClosed() throws Exception {
        assertThat(review(LINK)).contains("<details class=\"read\"").doesNotContain(" open=\"");
    }

    @Test
    void showsFindingsWithTheMostUrgentFirst() throws Exception {
        assertThat(review(LINK)).contains("SHOP/orders #42", "Sample result.").containsSubsequence(
                "SQL injection", "Shipped orders can now", "one database query", "Unused import", "Use the logger");
    }

    @Test
    void saysForEveryFindingWhatToDo() throws Exception {
        String html = review(LINK);

        assertThat(html.split("<li class=\"finding\">", -1)).hasSize(6);
        assertThat(html.split("<h3>What to do\\?</h3>", -1)).hasSize(6);
        assertThat(html).contains("Delete this import line.");
    }

    @Test
    void showsTheSummaryAndLetsTheUserCopyAFinding() throws Exception {
        assertThat(review(LINK)).contains("Adds a page that looks up an order", "Low review effort")
                .contains("data-copy=\"**Best practice:** Unused import.\n\n**What to do?** Delete this import line.\n\n`OrderController.java:1`\"");
    }

    @Test
    void explainsAWrongLink() throws Exception {
        assertThat(review("\"><script>alert(1)</script>")).contains("not a Bitbucket pull request link")
                .doesNotContain("<script>");
    }

    @Test
    void blocksReviewsStartedByOtherSites() throws Exception {
        mvc.perform(post("/review").header("Sec-Fetch-Site", "cross-site").param("url", LINK))
                .andExpect(status().isForbidden());
    }

    @ParameterizedTest
    @CsvSource({"http://10.0.0.5:8080, 200", "http://evil.example.com, 403", "http://10.0.0.5:9090, 403", "null, 403"})
    void blocksOtherSitesOnAPlainNetworkAddressToo(String origin, int expected) throws Exception {
        mvc.perform(post("/review").header("Host", "10.0.0.5:8080").header("Origin", origin).param("url", LINK))
                .andExpect(status().is(expected));
    }

    @Test
    void neverSendsTheTokenBack() throws Exception {
        assertThat(review(LINK, "bitbucketUrl", "https://other.example.com", "bitbucketToken", "secret-token"))
                .contains("not on the Bitbucket address in Settings").doesNotContain("secret-token");
    }

    /** Returns the HTML or the error at the end of the answer. */
    private String review(String url, String... settings) throws Exception {
        MockHttpServletRequestBuilder request = post("/review").cookie(new Cookie("language", "en")).param("url", url);
        for (int i = 0; i < settings.length; i += 2) {
            request.param(settings[i], settings[i + 1]);
        }
        String answer = mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode last = JsonMapper.shared().readTree(answer.substring(answer.stripTrailing().lastIndexOf('\n') + 1));
        return last.path("html").asString("") + last.path("error").asString("");
    }
}

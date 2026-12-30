package dev.codereview.web;

import dev.codereview.ConnectionSettings;
import dev.codereview.Language;
import dev.codereview.ReviewException;
import dev.codereview.bifrost.BifrostModels;
import dev.codereview.bitbucket.BitbucketPullRequests;
import dev.codereview.pullrequest.OpenPullRequests;
import dev.codereview.pullrequest.PullRequestRef;
import dev.codereview.review.Category;
import dev.codereview.review.ReviewResult;
import dev.codereview.review.ReviewService;
import dev.codereview.review.SavedReviews;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.thymeleaf.ITemplateEngine;
import org.thymeleaf.context.Context;

@Controller
class ReviewController {

    private static final Logger log = LoggerFactory.getLogger(ReviewController.class);

    private final ReviewService reviews;
    private final BitbucketPullRequests bitbucket;
    private final ReviewStream stream;
    private final SavedReviews saved;
    private final BifrostModels models;
    private final ITemplateEngine templates;
    private final ConnectionSettings defaults;
    private final boolean checkFindings;
    private final ShareAddress shareAddress;

    ReviewController(ReviewService reviews, BitbucketPullRequests bitbucket, ReviewStream stream,
                     SavedReviews saved, BifrostModels models, ITemplateEngine templates,
                     ShareAddress shareAddress,
                     @Value("${app.defaults.bitbucket-url:}") String bitbucketUrl,
                     @Value("${app.defaults.bifrost-url:}") String bifrostUrl,
                     @Value("${app.defaults.bifrost-model:}") String bifrostModel,
                     @Value("${app.review.check-findings:true}") boolean checkFindings) {
        this.reviews = reviews;
        this.bitbucket = bitbucket;
        this.stream = stream;
        this.saved = saved;
        this.models = models;
        this.templates = templates;
        this.shareAddress = shareAddress;
        this.defaults = new ConnectionSettings(bitbucketUrl, "", bifrostUrl, "", bifrostModel);
        this.checkFindings = checkFindings;
    }

    /** The last address is the short link to a review. The page reads it and asks for that review itself. */
    @GetMapping({"/", "/review", "/{project}/{repository}/{id:\\d+}"})
    String page(HttpServletRequest request, Model model) {
        model.addAttribute("shareAddress", shareAddress.of(request));
        model.addAttribute("defaults", defaults);
        model.addAttribute("checkFindings", checkFindings);
        return "index";
    }

    /** Returns one page of the list as HTML. */
    @PostMapping("/pull-requests")
    String openPullRequests(@RequestParam(defaultValue = "0") int start,
                            @ModelAttribute ConnectionSettings settings, Locale language, Model model) {
        try {
            OpenPullRequests open = bitbucket.listOpen(start, settings);
            Map<PullRequestRef, SavedReviews.Mark> marks = new HashMap<>();
            open.values().forEach(item ->
                    marks.put(item.ref(), saved.mark(item.ref(), item.commit(), Language.of(language))));
            model.addAttribute("open", open);
            model.addAttribute("marks", marks);
        } catch (ReviewException e) {
            log.warn("Listing pull requests failed: {}", e.getMessage(), e.getCause());
            model.addAttribute("error", e.text());
        }
        return "pull-requests";
    }

    /** Returns the names of the models, or an error. */
    @PostMapping("/models")
    @ResponseBody
    Map<String, Object> models(@ModelAttribute ConnectionSettings settings, Locale language) {
        try {
            return Map.of("models", models.list(settings));
        } catch (ReviewException e) {
            log.warn("Listing models failed: {}", e.getMessage(), e.getCause());
            return Map.of("error", e.text().in(language));
        }
    }

    /** @param again whether to review even when there is a saved review */
    @PostMapping("/review")
    void review(@RequestParam(defaultValue = "") String url, @RequestParam(defaultValue = "false") boolean again,
                @ModelAttribute ConnectionSettings settings, Locale language, HttpServletResponse response)
            throws IOException {
        stream.send(response, language, (progress, soFar) -> html(language, reviews.review(url, Language.of(language),
                again, settings, progress, result -> soFar.accept(() -> html(language, result)))));
    }

    private String html(Locale language, ReviewResult result) {
        return templates.process("result",
                new Context(language, Map.of("result", result, "categories", Category.values())));
    }
}

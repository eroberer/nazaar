package dev.codereview.review;

import dev.codereview.Text;
import java.util.List;
import java.util.Locale;

/** Made-up findings that match the sample pull request. */
final class SampleFindings {

    private static final String SERVICE = "src/main/java/shop/OrderService.java";
    private static final String CONTROLLER = "src/main/java/shop/OrderController.java";

    private SampleFindings() {
    }

    static Overview overview(Locale language) {
        return new Overview(Text.of("sample.summary").in(language), Overview.Effort.LOW);
    }

    static List<Finding> create(Locale language) {
        return List.of(
                finding(Category.BEST_PRACTICE, CONTROLLER, 1, "sample.import", language, null, null, null),
                finding(Category.BEST_PRACTICE, CONTROLLER, 7, "sample.logger", language,
                        "System.out.println(\"Loading order \" + id);",
                        "log.debug(\"Loading order {}\", id);", "logging"),
                finding(Category.PERFORMANCE, SERVICE, 14, "sample.query", language,
                        ".map(order -> customerRepository.load(order.getCustomerId()))",
                        "List<Long> ids = orders.stream().map(Order::getCustomerId).distinct().toList();\n"
                                + "return customerRepository.loadAll(ids);", null),
                finding(Category.REGRESSION, SERVICE, 8, "sample.cancel", language,
                        "order.setStatus(Status.CANCELLED);",
                        "if (order.isShipped()) {\n"
                                + "    throw new IllegalStateException(\"Order is already shipped\");\n"
                                + "}\n"
                                + "order.setStatus(Status.CANCELLED);", null),
                finding(Category.CRITICAL, SERVICE, 3, "sample.sql", language,
                        "String sql = \"SELECT * FROM orders WHERE id = '\" + id + \"'\";\n"
                                + "return jdbcTemplate.queryForObject(sql, orderMapper);",
                        "String sql = \"SELECT * FROM orders WHERE id = ?\";\n"
                                + "return jdbcTemplate.queryForObject(sql, orderMapper, id);", "database"));
    }

    private static Finding finding(Category category, String file, int line, String text, Locale language, String code,
                                   String suggestion, String skill) {
        String details = suggestion == null ? null : Text.of(text + ".details").in(language);
        return new Finding(category, file, line, Text.of(text).in(language), details,
                Text.of(text + ".action").in(language), code, suggestion, skill);
    }
}

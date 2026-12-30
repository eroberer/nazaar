package dev.codereview.pullrequest;

import dev.codereview.pullrequest.PullRequest.Change;
import dev.codereview.pullrequest.PullRequest.ChangedFile;
import dev.codereview.pullrequest.PullRequest.ProjectSkill;
import java.util.List;
import java.util.stream.Collectors;

/** A made-up pull request, shown while no Bitbucket address is set. */
public final class SamplePullRequest {

    private static final String SERVICE = """
             public class OrderService {
            +    public Order findOrder(String id) {
            +        String sql = "SELECT * FROM orders WHERE id = '" + id + "'";
            +        return jdbcTemplate.queryForObject(sql, orderMapper);
            +    }
            +
                 public void cancel(Order order) {
            -        if (order.isShipped()) {
            -            throw new IllegalStateException("Order is already shipped");
            -        }
                     order.setStatus(Status.CANCELLED);
                     orderRepository.save(order);
                 }
            +
            +    public List<Customer> customersOf(List<Order> orders) {
            +        return orders.stream()
            +                .map(order -> customerRepository.load(order.getCustomerId()))
            +                .toList();
            +    }
             }
            """;

    private static final String CONTROLLER = """
            +import java.util.Date;
            +
            +@RestController
            +public class OrderController {
            +    @GetMapping("/orders/{id}")
            +    public Order get(@PathVariable String id) {
            +        System.out.println("Loading order " + id);
            +        return orderService.findOrder(id);
            +    }
            +}
            """;

    private SamplePullRequest() {
    }

    public static PullRequest create(PullRequestRef ref) {
        return new PullRequest(ref, "Add order lookup", "", "Sample Author", "feature/order-lookup", "main",
                List.of(file("src/main/java/shop/OrderService.java", Change.CHANGED, SERVICE),
                        file("src/main/java/shop/OrderController.java", Change.ADDED, CONTROLLER)),
                List.of(), List.of(new ProjectSkill("logging", "Use SLF4J for logging. Never use System.out."),
                        new ProjectSkill("database", "Always use query parameters in SQL.")),
                List.of(), List.of(), true);
    }

    /** The new content is the diff without its removed lines and its leading markers. */
    private static ChangedFile file(String path, Change change, String diff) {
        String content = diff.lines()
                .filter(line -> !line.startsWith("-"))
                .map(line -> line.substring(1))
                .collect(Collectors.joining("\n", "", "\n"));
        return new ChangedFile(path, path, change, diff, content);
    }
}

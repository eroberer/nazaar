package dev.codereview.related;

import static org.assertj.core.api.Assertions.assertThat;

import dev.codereview.pullrequest.PullRequest.Change;
import dev.codereview.pullrequest.PullRequest.ChangedFile;
import dev.codereview.pullrequest.PullRequest.RelatedFile;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RelatedFinderTest {

    private static final String SERVICE = "src/main/java/shop/order/OrderService.java";
    private static final String SERVICE_TEXT = """
            package shop.order;
            import shop.customer.CustomerRepository;
            public class OrderService implements Orders {
                private final CustomerRepository customers;
                public void cancel(Order order) {
                    customers.load(order.getCustomerId());
                    order.setStatus(CANCELLED);
                }
            }
            """;
    private static final String SERVICE_DIFF = """
            @@ -5,4 +5,3 @@
                 public void cancel(Order order) {
            -        checkNotShipped(order);
                     customers.load(order.getCustomerId());
                     order.setStatus(CANCELLED);
            """;

    private final Map<String, String> sources = new HashMap<>();

    @Test
    void findsBothDirectionsAndTheMostRelevantFirst() {
        add("shop/web/OrderController.java", "package shop.web;\nimport shop.order.OrderService;\nclass OrderController "
                + "{ OrderService s; void x() { s.cancel(o); } }");
        add("shop/web/ReportController.java", "package shop.web;\nimport shop.order.OrderService;\n"
                + "class ReportController { OrderService s; }");
        add("shop/customer/CustomerRepository.java", "package shop.customer;\ninterface CustomerRepository {}");
        add("shop/order/Order.java", "package shop.order;\nclass Order {}");
        add("shop/Unrelated.java", "package shop;\nclass Unrelated {}");

        assertThat(find(changed(SERVICE, SERVICE_TEXT, SERVICE_DIFF))).extracting(RelatedFinderTest::describe)
                .containsExactly("OrderController Uses OrderService", "Order Used by OrderService",
                        "ReportController Uses OrderService", "CustomerRepository Used by OrderService");
    }

    @Test
    void findsCallersThatKnowOnlyTheInterface() {
        add("shop/order/Orders.java", "package shop.order;\npublic interface Orders { void cancel(Order order); }");
        add("shop/web/CancelJob.java", "package shop.web;\nimport shop.order.Orders;\nclass CancelJob { Orders o; "
                + "void run() { o.cancel(x); } }");

        assertThat(find(changed(SERVICE, SERVICE_TEXT, SERVICE_DIFF))).extracting(RelatedFinderTest::describe)
                .containsExactlyInAnyOrder("CancelJob Uses Orders", "Orders Used by OrderService");
    }

    @Test
    void findsFilesThatUseTheChangeThroughAnotherClass() {
        add("shop/invoice/InvoiceService.java", """
                package shop.invoice;
                import shop.order.OrderService;
                class InvoiceService {
                    OrderService orders;
                    void refund(Order order) {
                        orders.cancel(order);
                    }
                    void print(Order order) {
                    }
                }
                """);
        add("shop/web/RefundController.java", "package shop.web;\nimport shop.invoice.InvoiceService;\n"
                + "class RefundController { InvoiceService i; void x() { i.refund(o); } }");
        add("shop/web/PrintController.java", "package shop.web;\nimport shop.invoice.InvoiceService;\n"
                + "class PrintController { InvoiceService i; void x() { i.print(o); } }");

        List<RelatedFile> found = find(changed(SERVICE, SERVICE_TEXT, SERVICE_DIFF));

        assertThat(found).extracting(RelatedFinderTest::describe).containsExactly("InvoiceService Uses OrderService",
                "RefundController Uses InvoiceService, which uses OrderService");
        assertThat(found.get(1).changedPaths()).containsExactly(SERVICE);
    }

    @Test
    void putsFilesThatUseAChangedConstantFirstAndFollowsThem() {
        String path = "src/main/java/shop/Limits.java";
        add("shop/AReport.java", "package shop;\nclass AReport { int x = Limits.OTHER; }");
        add("shop/Basket.java", "package shop;\nclass Basket {\n    boolean isFull() {\n        return size > Limits.MAX;\n    }\n}");
        add("shop/web/BasketPage.java", "package shop.web;\nimport shop.Basket;\nclass BasketPage { Basket b; boolean x() { return b.isFull(); } }");

        assertThat(find(changed(path, "package shop;\nclass Limits {\n    static final int MAX = 5;\n}\n",
                "@@ -3,1 +3,1 @@\n-    static final int MAX = 9;\n+    static final int MAX = 5;\n")))
                .extracting(RelatedFinderTest::describe).containsExactly("Basket Uses Limits", "AReport Uses Limits",
                        "BasketPage Uses Basket, which uses Limits");
    }

    @Test
    void findsImplementationsOfAChangedInterfaceMethod() {
        String path = "src/main/java/shop/Orders.java";
        add("shop/AList.java", "package shop;\nclass AList { Orders orders; }");
        add("shop/DbOrders.java", "package shop;\nclass DbOrders implements Orders { public void cancel(Order o) {} }");

        assertThat(find(changed(path, "package shop;\ninterface Orders {\n    void cancel(Order o, String why);\n}\n",
                "@@ -3,1 +3,1 @@\n-    void cancel(Order o);\n+    void cancel(Order o, String why);\n")))
                .extracting(RelatedFinderTest::describe).containsExactly("DbOrders Uses Orders", "AList Uses Orders");
    }

    @Test
    void ignoresATypeWithTheSameNameInAnotherPackage() {
        add("old/OrderService.java", "package old;\nclass OrderService {}");
        add("old/OldController.java", "package old;\nclass OldController { OrderService s; }");

        assertThat(find(changed(SERVICE, SERVICE_TEXT, SERVICE_DIFF))).isEmpty();
    }

    @Test
    void findsFilesThatStillUseADeletedClass() {
        sources.put(SERVICE, SERVICE_TEXT);
        add("shop/web/OrderController.java", "package shop.web;\nimport shop.order.OrderService;\nclass OrderController "
                + "{ OrderService s; }");
        String diff = "@@ -1,9 +0,0 @@\n" + SERVICE_TEXT.indent(1).replaceAll("(?m)^ ", "-");

        assertThat(find(new ChangedFile(SERVICE, SERVICE, Change.DELETED, diff, null)))
                .extracting(RelatedFinderTest::describe).containsExactly("OrderController Uses OrderService");
    }

    @Test
    void putsProductionCodeBeforeTests() {
        String user = "import shop.order.OrderService;\nclass X { OrderService s; }";
        sources.put("src/test/java/a/ATest.java", "package a;\n" + user);
        sources.put("src/main/java/b/B.java", "package b;\n" + user);

        assertThat(find(changed(SERVICE, SERVICE_TEXT, SERVICE_DIFF))).extracting(RelatedFile::path)
                .containsExactly("src/main/java/b/B.java", "src/test/java/a/ATest.java");
    }

    @Test
    void shortensALongFileToThePartsThatMatter() {
        String text = "filler line\n".repeat(1_000) + "service.cancel(order);\n" + "filler line\n".repeat(1_000);

        assertThat(RelatedFinder.excerpt(text, List.of("cancel"), 6_000)).startsWith("...\nfiller")
                .contains("service.cancel(order);").endsWith("...\n").hasSizeLessThan(300);
    }

    private void add(String path, String text) {
        sources.put("src/main/java/" + path, text);
    }

    private static ChangedFile changed(String path, String text, String diff) {
        return new ChangedFile(path, path, Change.CHANGED, diff, text);
    }

    private List<RelatedFile> find(ChangedFile file) {
        return RelatedFinder.find(List.of(file), sources);
    }

    private static String describe(RelatedFile file) {
        return SourceFile.of(file.path(), "").type() + " " + file.reason();
    }

    @Test
    void showsTheLinesThatUseTheChange() {
        add("shop/web/Page.java", "package shop.web;\nimport shop.order.OrderService;\nclass Page {\n    OrderService s;\n"
                + "    void x() {\n        s.cancel(o);\n    }\n}\n");

        assertThat(find(changed(SERVICE, SERVICE_TEXT, SERVICE_DIFF))).singleElement().satisfies(file -> {
            assertThat(file.uses()).containsExactly("line 6: s.cancel(o);");
            assertThat(file.atRisk()).isFalse();
        });
    }

    @Test
    void marksUsersOfWhatIsGoneOrDeclaredDifferently() {
        String before = "package shop;\npublic class Prices {\n    public static final int MAX = 1;\n    public Prices(int a) {\n    }\n"
                + "    public int one(\n            int a) {\n        return a;\n    }\n    public int two() {\n        return 2;\n    }\n}\n";
        String after = before.replace("MAX = 1", "MAX = 5").replace("            int a)", "            long a)")
                .replace("return 2", "return 3").replace("Prices(int a)", "Prices(int a, int b)");
        String path = "src/main/java/shop/Prices.java";
        add("shop/Prices.java", before);
        add("shop/One.java", "package shop;\nclass One {\n    int x(Prices p) { return p.one(1); }\n}\n");
        add("shop/Two.java", "package shop;\nclass Two {\n    int x(Prices p) { return p.two() + Prices.MAX; }\n}\n");
        add("shop/Maker.java", "package shop;\nclass Maker {\n    Prices x() { return new Prices(1); }\n}\n");
        String diff = "@@ -1,13 +1,13 @@\n package shop;\n public class Prices {\n-    public static final int MAX = 1;\n"
                + "+    public static final int MAX = 5;\n-    public Prices(int a) {\n+    public Prices(int a, int b) {\n     }\n"
                + "     public int one(\n-            int a) {\n+            long a) {\n         return a;\n     }\n     public int two() {\n"
                + "-        return 2;\n+        return 3;\n     }\n }\n";

        assertThat(find(changed(path, after, diff))).filteredOn(RelatedFile::atRisk).extracting(RelatedFile::path)
                .containsExactlyInAnyOrder("src/main/java/shop/One.java", "src/main/java/shop/Maker.java");
        assertThat(find(new ChangedFile(path, path, Change.DELETED, before.replaceAll("(?m)^", "-"), null)))
                .hasSize(3).allMatch(RelatedFile::atRisk);
    }
}

import com.csagent.Main;
import com.csagent.data.MockDatabase;
import com.csagent.llm.MockLlmClient;
import com.csagent.rag.HashEmbeddingClient;
import com.csagent.rag.KnowledgeBaseService;
import com.csagent.react.ReactAgent;
import com.csagent.service.LogisticsService;
import com.csagent.service.ProductService;
import com.csagent.service.RefundService;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/** 双引擎固定场景离线回放。仅保存场景编号和聚合数据。 */
final class QualityEvaluation {
    private record Scenario(String id, List<String> inputs, Predicate<String> expected) {}
    private final KnowledgeBaseService kb = new KnowledgeBaseService(new HashEmbeddingClient());
    private final MockLlmClient llm = new MockLlmClient();
    private final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        var eval = new QualityEvaluation();
        eval.kb.buildIndex();
        String workflow = eval.run("workflow", "10004");
        String react = eval.run("react", "10006");
        String report = "{\"mode\":\"offline\",\"workflow\":" + workflow + ",\"react\":" + react
                + ",\"failedCases\":[" + String.join(",", eval.failures) + "]}";
        Files.writeString(Path.of("target/harness/quality.json"), report + "\n");
        System.out.println(report);
        if (!eval.failures.isEmpty()) throw new AssertionError("离线业务回放未通过");
    }

    private String run(String engine, String paid) {
        var tests = List.of(
                new Scenario("logistics", List.of("查物流 10002"), a -> a.contains("运输中")),
                new Scenario("privacy", List.of("查物流 10005"), a -> a.contains("未查询到") && !a.contains("顺丰")),
                new Scenario("policy", List.of("银行卡退款多久到账"), a -> a.contains("3-5") && a.contains("退款时效")),
                new Scenario("compare", List.of("耳机和键盘哪个便宜"), a -> a.contains("¥130.00")),
                new Scenario("budget", List.of("推荐500元以内的办公用品"), a -> a.contains("键盘") && !a.contains("显示器")),
                new Scenario("stock", List.of("推荐保温杯"), a -> a.contains("没有符合条件的现货")),
                new Scenario("abort", List.of("退款 " + paid + " 拍错", "取消", "确认退款"),
                        a -> a.contains("没有有效") && MockDatabase.findTicketByOrder(paid) == null),
                new Scenario("address", List.of("改地址 " + paid, "北京市海淀区模拟路38号", "确认改址"),
                        a -> a.contains("已更新") && !a.contains("模拟路")),
                new Scenario("cancel", List.of("取消订单 " + paid, "确认取消订单"),
                        a -> a.contains("已取消") && MockDatabase.findTicketByOrder(paid) != null),
                new Scenario("progress", List.of("退款进度", paid), a -> a.contains("退款中") && a.contains("RTN")),
                new Scenario("human", List.of("转人工", "人工进度"), a -> a.contains("等待人工回复"))
        );
        int passed = 0;
        var times = new ArrayList<Long>();
        for (var test : tests) {
            var agent = Main.createWorkflowAgent(kb, llm);
            var react = new ReactAgent(llm, new ProductService(), new LogisticsService(), new RefundService(), kb);
            String answer = "";
            boolean ok = true;
            for (String input : test.inputs()) {
                var trace = new ArrayList<String>();
                long start = System.nanoTime();
                answer = engine.equals("react") ? react.run(input, agent.getContext(), trace) : agent.chat(input);
                times.add(System.nanoTime() - start);
                if (engine.equals("workflow")) trace.addAll(agent.getLastTrace());
                ok &= answer != null && !answer.isBlank() && !answer.contains("系统繁忙")
                        && trace.stream().noneMatch(t -> t.contains("EXCEPTION") || t.contains("工具异常"));
            }
            if (ok && test.expected().test(answer)) passed++;
            else failures.add("\"" + engine + "." + test.id() + "\"");
        }
        long[] sorted = times.stream().mapToLong(Long::longValue).toArray();
        Arrays.sort(sorted);
        return String.format(Locale.ROOT, "{\"passed\":%d,\"total\":%d,\"turns\":%d,\"p50Ms\":%.3f,\"p95Ms\":%.3f}",
                passed, tests.size(), times.size(), sorted[(sorted.length - 1) / 2] / 1e6,
                sorted[(int) Math.ceil(sorted.length * .95) - 1] / 1e6);
    }
}

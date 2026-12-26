package com.csagent;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class UsageReportTest {
    private final UsageReport priced = new UsageReport(Map.of("CS_INPUT_CNY_PER_MILLION", "2",
            "CS_OUTPUT_CNY_PER_MILLION", "5", "CS_EMBED_CNY_PER_MILLION", "0.5"));

    public void testChatAndEmbeddingRates() {
        priced.record(false, 200, "{\"choices\":[],\"usage\":{\"prompt_tokens\":100,\"completion_tokens\":20}}");
        priced.record(true, 200, "{\"usage\": {\"total_tokens\": 40}}");
        priced.turn(2_000_000L, List.of("[human] 2ms → END"));
        String report = priced.summary();
        check(report.contains("输入 100，输出 20，向量 40") && report.contains("¥0.00032000"));
        check(report.contains("人工相关轮次 1") && report.contains("平均 2 ms"));
    }

    public void testMissingRateOrMissingUsageIsExplicit() {
        var noRate = new UsageReport(Map.of());
        noRate.record(false, 200, "{\"usage\":{\"input_tokens\":2,\"output_tokens\":3}}");
        check(noRate.summary().contains("缺少适用单价"));
        priced.record(false, 503, "PRIVATE");
        check(priced.summary().contains("缺少用量") && !priced.summary().contains("PRIVATE"));
        priced.record(false, 200, "{\"usage\":{\"input_tokens\":2,\"output_tokens\":3}}");
        check(priced.summary().contains("聊天 2") && priced.summary().contains("失败 1")
                && priced.summary().contains("仅已知用量"));
    }

    public void testOnlyDirectUsageFieldsCount() {
        priced.record(false, 200, "{\"usage\":{\"details\":{\"input_tokens\":88},\"input_tokens\":1,\"output_tokens\":2}}");
        priced.record(false, 200, "{\"usage\":{},\"meta\":{\"input_tokens\":80,\"output_tokens\":50}}");
        check(priced.summary().contains("输入 1，输出 2") && priced.summary().contains("缺少用量 1"));
    }

    public void testCliCountsIndexAndChatCalls() throws Exception {
        var vectors = new AtomicInteger();
        var chats = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                String json;
                if (exchange.getRequestURI().getPath().equals("/embeddings")) {
                    vectors.incrementAndGet();
                    json = "{\"data\":[{\"embedding\":[1,0]}],\"usage\":{\"total_tokens\":40}}";
                } else {
                    chats.incrementAndGet();
                    json = "{\"choices\":[{\"message\":{\"content\":\"ok\"}}],\"usage\":{\"prompt_tokens\":100,\"completion_tokens\":20}}";
                }
                byte[] body = json.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-XX:-UsePerfData", "-Dfile.encoding=UTF-8", "-cp", "target/classes", "com.csagent.Main");
            builder.environment().putAll(Map.of("OPENAI_API_KEY", "local-fixture",
                    "OPENAI_BASE_URL", "http://127.0.0.1:" + server.getAddress().getPort(),
                    "OPENAI_EMBEDDING_MODEL", "vector-fixture", "OPENAI_MODEL", "chat-fixture",
                    "AGENT_ENGINE", "workflow", "CS_DEMO_BUYER", "demo-a", "CS_DESK_URL", "",
                    "CS_INPUT_CNY_PER_MILLION", "2", "CS_OUTPUT_CNY_PER_MILLION", "5", "CS_EMBED_CNY_PER_MILLION", "0.5"));
            var process = builder.start();
            try {
                try (var input = process.getOutputStream()) {
                    input.write("查物流 10002\n/stats\n/exit\n".getBytes(StandardCharsets.UTF_8));
                }
                check(process.waitFor(20, TimeUnit.SECONDS) && process.exitValue() == 0);
                String result = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                check(chats.get() > 0 && vectors.get() > 0);
                check(result.contains("聊天 " + chats + "，向量 " + vectors + "，失败 0，缺少用量 0"));
                check(result.contains("输入 " + 100 * chats.get() + "，输出 " + 20 * chats.get() + "，向量 " + 40 * vectors.get()));
                check(result.contains(String.format(java.util.Locale.ROOT, "¥%.8f", (300 * chats.get() + 20 * vectors.get()) / 1e6)));
            } finally {
                if (process.isAlive()) process.destroyForcibly();
            }
        } finally {
            server.stop(0);
        }
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("用量统计或计费结果异常");
    }
}

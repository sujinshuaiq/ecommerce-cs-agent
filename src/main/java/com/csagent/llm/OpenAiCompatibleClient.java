package com.csagent.llm;

import com.csagent.core.Intent;
import com.csagent.core.SessionContext;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

/**
 * OpenAI 兼容接口客户端（GPT / DeepSeek / Qwen / Kimi 等均可接入）。
 *
 * 通过环境变量配置：
 *   OPENAI_API_KEY   必填，API 密钥
 *   OPENAI_BASE_URL  选填，默认 https://api.openai.com/v1
 *   OPENAI_MODEL     选填，默认 gpt-4o-mini
 *
 * 调用失败时自动降级为 MockLlmClient，保证对话不中断（兜底策略）。
 */
public class OpenAiCompatibleClient implements LlmClient {

    private static final Duration RETRY_DELAY = Duration.ofMillis(200);
    private final String apiKey;
    private final String baseUrl;
    private final String model;
    private final Duration timeout;
    private final MockLlmClient fallback = new MockLlmClient();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public OpenAiCompatibleClient() {
        this(EnvConfig.get("OPENAI_API_KEY"), EnvConfig.get("OPENAI_BASE_URL"),
                EnvConfig.get("OPENAI_MODEL"), Duration.ofSeconds(30));
    }

    OpenAiCompatibleClient(String apiKey, String url, String m, Duration timeout) {
        this.apiKey = apiKey;
        this.timeout = timeout;
        this.baseUrl = (url == null || url.isBlank()) ? "https://api.openai.com/v1" : url;
        this.model = (m == null || m.isBlank()) ? "gpt-4o-mini" : m;
    }

    public static boolean available() {
        return EnvConfig.get("OPENAI_API_KEY") != null;
    }

    @Override
    public String reply(SessionContext ctx, Intent intent, String userInput, String toolOutput) {
        String systemPrompt = """
                你是一个电商平台的专业客服「小E」，负责售前咨询、物流查询、退换货申请。
                要求：
                1. 语气亲切专业，回答简洁，突出关键信息；
                2. 所有事实信息（价格、库存、物流、退款状态）只能来自【工具查询结果】，禁止编造；
                3. 工具查询结果为空或异常时，引导用户核对信息或转人工，不得虚构；
                4. 回复使用中文。""";

        String userMsg = "【用户意图】" + intent.getLabel() + "\n"
                + "【用户问题】" + userInput + "\n"
                + "【工具查询结果】\n" + toolOutput + "\n"
                + "请基于工具查询结果回复用户。";

        String answer = callLlm(systemPrompt, userMsg);
        return answer != null ? answer : fallback.reply(ctx, intent, userInput, toolOutput);
    }

    @Override
    public String answerWithContext(String question, List<String> contexts, List<String> sources) {
        String systemPrompt = """
                你是电商平台的专业客服「小E」。请严格基于【知识库原文】回答用户问题。
                要求：
                1. 只能使用知识库原文中的信息，禁止补充任何原文没有的事实、数字、承诺；
                2. 原文没有覆盖的内容，明确说"该问题建议咨询人工客服"，不得编造；
                3. 回答简洁口语化，突出与问题最相关的条款；
                4. 回复使用中文。""";

        String contextText = contexts.stream()
                .map(c -> "- " + c)
                .collect(Collectors.joining("\n"));
        String userMsg = "【知识库原文】\n" + contextText + "\n\n【用户问题】" + question;

        String answer = callLlm(systemPrompt, userMsg);
        if (answer != null) {
            String sourceText = sources.stream().distinct().collect(Collectors.joining("》、《"));
            return answer + "\n\n（来源：《" + sourceText + "》）";
        }
        return fallback.answerWithContext(question, contexts, sources);
    }

    /** 统一的 chat/completions 调用；失败返回 null 由上层降级 */
    private String callLlm(String systemPrompt, String userMsg) {
        String body = buildRequestJson(systemPrompt, userMsg);
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/chat/completions"))
                    .timeout(timeout)
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            long deadline = System.nanoTime() + timeout.toNanos();
            HttpResponse<String> resp = send(req, deadline);
            int status = resp.statusCode();
            // 仅重试明确的网关/服务暂不可用响应，不重放超时或被限流的请求。
            if ((status == 502 || status == 503 || status == 504)
                    && resp.headers().firstValue("Retry-After").isEmpty()
                    && deadline - System.nanoTime() > RETRY_DELAY.toNanos()) {
                System.err.println("[LLM] HTTP " + status + "，即将重试一次");
                Thread.sleep(RETRY_DELAY.toMillis());
                resp = send(req, deadline);
            }
            if (resp.statusCode() == 200) {
                String content = extractContent(resp.body());
                if (content != null && !content.isBlank()) return content;
                System.err.println("[LLM] 响应缺少有效内容，已降级为离线模式");
            } else {
                System.err.println("[LLM] 调用失败 HTTP " + resp.statusCode() + "，已降级为离线模式");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.err.println("[LLM] 调用中断，已降级为离线模式");
        } catch (TimeoutException | ExecutionException | RuntimeException e) {
            Throwable cause = e instanceof ExecutionException ? e.getCause() : e;
            System.err.println("[LLM] 调用异常：" + cause.getClass().getSimpleName() + "，已降级为离线模式");
        }
        return null;
    }

    // 两次请求、退避和响应体读取共用同一个时限。
    private HttpResponse<String> send(HttpRequest request, long deadline)
            throws ExecutionException, TimeoutException, InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        if (deadline - System.nanoTime() <= 0) throw new TimeoutException();
        var pending = http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        HttpResponse<String> result = null;
        try {
            result = pending.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            return result;
        } catch (TimeoutException | InterruptedException e) {
            pending.cancel(true);
            throw e;
        } finally {
            onResponse(result == null ? 0 : result.statusCode(), result == null ? "" : result.body());
        }
    }

    /** 可选用量统计。实现方仅提取 usage，不记录原始响应。 */
    protected void onResponse(int status, String body) {}

    @Override
    public String modelName() {
        return model + " @ " + baseUrl;
    }

    // ---- 极简 JSON 构造/解析（避免引入第三方依赖） ----

    private String buildRequestJson(String system, String user) {
        return "{\"model\":\"" + model + "\",\"messages\":["
                + "{\"role\":\"system\",\"content\":" + jsonString(system) + "},"
                + "{\"role\":\"user\",\"content\":" + jsonString(user) + "}]}";
    }

    private String jsonString(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(c);
            }
        }
        return sb.append("\"").toString();
    }

    /** 从 chat/completions 响应中提取第一个 choice 的 content */
    private String extractContent(String json) {
        int idx = json.indexOf("\"message\"");
        if (idx < 0) return null;
        int keyIdx = json.indexOf("\"content\"", idx);
        if (keyIdx < 0) return null;
        int colon = json.indexOf(':', keyIdx);
        if (colon < 0) return null;
        int start = colon + 1;
        while (start < json.length() && Character.isWhitespace(json.charAt(start))) start++;
        if (start == json.length() || json.charAt(start) != '"') return null;
        StringBuilder sb = new StringBuilder();
        for (int i = start + 1; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '\\' && i + 1 < json.length()) {
                char n = json.charAt(++i);
                switch (n) {
                    case 'n' -> sb.append('\n');
                    case 't' -> sb.append('\t');
                    case 'r' -> sb.append('\r');
                    case '"' -> sb.append('"');
                    case '\\' -> sb.append('\\');
                    default -> sb.append(n);
                }
            } else if (c == '"') {
                return sb.toString();
            } else {
                sb.append(c);
            }
        }
        return null;
    }
}

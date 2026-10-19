package com.csagent.llm;

import com.csagent.core.Intent;
import com.csagent.core.SessionContext;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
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

    private final String apiKey;
    private final String baseUrl;
    private final String model;
    private final MockLlmClient fallback = new MockLlmClient();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public OpenAiCompatibleClient() {
        this.apiKey = EnvConfig.get("OPENAI_API_KEY");
        String url = EnvConfig.get("OPENAI_BASE_URL");
        this.baseUrl = (url == null || url.isBlank()) ? "https://api.openai.com/v1" : url;
        String m = EnvConfig.get("OPENAI_MODEL");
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
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 200) {
                return extractContent(resp.body());
            }
            System.err.println("[LLM] 调用失败 HTTP " + resp.statusCode() + "，已降级为离线模式");
        } catch (Exception e) {
            System.err.println("[LLM] 调用异常：" + e.getMessage() + "，已降级为离线模式");
        }
        return null;
    }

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
        int start = json.indexOf('"', colon + 1);
        if (start < 0) return null;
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

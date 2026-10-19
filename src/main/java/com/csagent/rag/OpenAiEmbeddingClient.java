package com.csagent.rag;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 真实 Embedding API 客户端（OpenAI 兼容 /embeddings 接口）。
 * 环境变量：OPENAI_API_KEY（必填）、OPENAI_BASE_URL、OPENAI_EMBEDDING_MODEL（默认 text-embedding-3-small）。
 * 调用失败自动降级为 HashEmbeddingClient，保证服务可用（降级策略）。
 */
public class OpenAiEmbeddingClient implements EmbeddingClient {

    private final String apiKey;
    private final String baseUrl;
    private final String model;
    private final HashEmbeddingClient fallback = new HashEmbeddingClient();
    /** 熔断开关：远程 Embedding 首次失败后永久走本地，避免每个文本块都重试刷屏 */
    private volatile boolean remoteBroken = false;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10)).build();

    public OpenAiEmbeddingClient() {
        this.apiKey = com.csagent.llm.EnvConfig.get("OPENAI_API_KEY");
        String url = com.csagent.llm.EnvConfig.get("OPENAI_BASE_URL");
        this.baseUrl = (url == null || url.isBlank()) ? "https://api.openai.com/v1" : url;
        String m = com.csagent.llm.EnvConfig.get("OPENAI_EMBEDDING_MODEL");
        this.model = (m == null || m.isBlank()) ? "text-embedding-3-small" : m;
    }

    public static boolean available() {
        return com.csagent.llm.EnvConfig.get("OPENAI_API_KEY") != null;
    }

    @Override
    public float[] embed(String text) {
        if (remoteBroken) {
            return fallback.embed(text);
        }
        try {
            String body = "{\"model\":\"" + model + "\",\"input\":" + jsonString(text) + "}";
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/embeddings"))
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 200) {
                float[] v = parseEmbedding(resp.body());
                if (v != null) return v;
            }
            // 打印服务端返回内容（前 200 字符）便于定位，随后熔断
            String detail = resp.body() == null ? "" : resp.body().substring(0, Math.min(200, resp.body().length()));
            System.err.println("[Embedding] 远程调用失败 HTTP " + resp.statusCode()
                    + "：" + detail + "\n[Embedding] 已熔断远程 Embedding，后续全部使用离线向量（不影响对话功能）");
            remoteBroken = true;
        } catch (Exception e) {
            System.err.println("[Embedding] 远程调用异常：" + e.getMessage()
                    + "\n[Embedding] 已熔断远程 Embedding，后续全部使用离线向量（不影响对话功能）");
            remoteBroken = true;
        }
        return fallback.embed(text);
    }

    @Override
    public int dimension() {
        return 1536;
    }

    @Override
    public String name() {
        return model + " @ " + baseUrl;
    }

    @Override
    public double defaultRelevanceThreshold() {
        // 语义向量实测：无关中文文本余弦相似度常聚集在 0.3~0.5，相关知识一般 ≥0.65
        return 0.65;
    }

    private String jsonString(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r") + "\"";
    }

    /** 从响应中提取 embedding 数组 */
    private float[] parseEmbedding(String json) {
        int idx = json.indexOf("\"embedding\"");
        if (idx < 0) return null;
        int start = json.indexOf('[', idx);
        int end = json.indexOf(']', start);
        if (start < 0 || end < 0) return null;
        String[] parts = json.substring(start + 1, end).split(",");
        List<Float> values = new ArrayList<>(parts.length);
        for (String p : parts) {
            p = p.trim();
            if (!p.isEmpty()) values.add(Float.parseFloat(p));
        }
        float[] v = new float[values.size()];
        for (int i = 0; i < v.length; i++) v[i] = values.get(i);
        return v;
    }
}

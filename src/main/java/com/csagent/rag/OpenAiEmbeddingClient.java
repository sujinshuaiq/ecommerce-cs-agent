package com.csagent.rag;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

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
        this(com.csagent.llm.EnvConfig.get("OPENAI_API_KEY"), com.csagent.llm.EnvConfig.get("OPENAI_BASE_URL"),
                com.csagent.llm.EnvConfig.get("OPENAI_EMBEDDING_MODEL"));
    }

    OpenAiEmbeddingClient(String apiKey, String url, String m) {
        this.apiKey = apiKey;
        this.baseUrl = (url == null || url.isBlank()) ? "https://api.openai.com/v1" : url;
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
            var pending = http.sendAsync(req, HttpResponse.BodyHandlers.ofString());
            HttpResponse<String> resp = null;
            try {
                resp = pending.get(req.timeout().orElseThrow().toMillis(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException | InterruptedException e) {
                pending.cancel(true);
                throw e;
            } finally {
                onResponse(resp == null ? 0 : resp.statusCode(), resp == null ? "" : resp.body());
            }
            if (resp.statusCode() == 200) {
                float[] v = parseEmbedding(resp.body());
                if (v != null && v.length > 0) return v;
                disableRemote("无效向量");
            } else {
                disableRemote("HTTP " + resp.statusCode());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.err.println("[Embedding] 调用中断，本次使用离线向量");
        } catch (TimeoutException | ExecutionException | RuntimeException e) {
            Throwable cause = e instanceof ExecutionException ? e.getCause() : e;
            disableRemote(cause.getClass().getSimpleName());
        }
        return fallback.embed(text);
    }

    /** 可选用量统计。实现方仅提取 usage，不记录原始响应。 */
    protected void onResponse(int status, String body) {}

    private void disableRemote(String reason) {
        remoteBroken = true;
        System.err.println("[Embedding] " + reason + "，已熔断，后续使用离线向量");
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
            if (p.isEmpty()) return null;
            float value = Float.parseFloat(p);
            if (!Float.isFinite(value)) return null;
            values.add(value);
        }
        float[] v = new float[values.size()];
        for (int i = 0; i < v.length; i++) v[i] = values.get(i);
        return v;
    }
}

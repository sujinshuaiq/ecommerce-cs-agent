package com.csagent.llm;

import com.csagent.LocalModel;
import com.csagent.core.Intent;

import java.io.IOException;
import java.time.Duration;

public class OpenAiCompatibleClientTest {
    private static final String PATH = "/chat/completions";

    private String reply(String url, Duration timeout) {
        var client = new OpenAiCompatibleClient("PRIVATE_KEY", url, "test", timeout);
        return client.reply(null, Intent.LOGISTICS, "PRIVATE_INPUT", "offline-result");
    }

    public void testRetryOnceThenRecover() throws IOException {
        try (var model = new LocalModel(PATH, "{\"message\":{\"content\":\"ok\"}}", 503, 200)) {
            String answer = reply(model.url(), Duration.ofSeconds(5));
            if (!"ok".equals(answer)) throw new AssertionError("未恢复远程回复");
            model.verify(2, "503");
        }
    }

    public void testRetryLimit() throws IOException {
        try (var model = new LocalModel(PATH, "PRIVATE_BODY", 502)) {
            expectFallback(reply(model.url(), Duration.ofSeconds(5)));
            model.verify(2, "502");
        }
    }

    public void testNoRetryForInvalidCredentials() throws IOException {
        try (var model = new LocalModel(PATH, "PRIVATE_BODY", 401)) {
            expectFallback(reply(model.url(), Duration.ofSeconds(5)));
            model.verify(1, "401");
        }
    }

    public void testNoRetryIfServerRequestsDelay() throws IOException {
        try (var model = new LocalModel(PATH, "PRIVATE_BODY", 503)) {
            model.sendRetryAfter();
            expectFallback(reply(model.url(), Duration.ofSeconds(5)));
            model.verify(1, "503");
        }
    }

    public void testRateLimitFallsBackImmediately() throws IOException {
        try (var model = new LocalModel(PATH, "PRIVATE_BODY", 429)) {
            expectFallback(reply(model.url(), Duration.ofSeconds(5)));
            model.verify(1, "429");
        }
    }

    public void testNullContentDoesNotLeakNextField() throws IOException {
        try (var model = new LocalModel(PATH, "{\"message\":{\"content\":null,\"other\":\"PRIVATE\"}}", 200)) {
            expectFallback(reply(model.url(), Duration.ofSeconds(5)));
            model.verify(1, "响应缺少有效内容");
        }
    }

    public void testStalledBodyTimesOut() throws IOException {
        try (var model = new LocalModel(PATH, null, 200)) {
            expectFallback(reply(model.url(), Duration.ofSeconds(1)));
            model.verify(1, "TimeoutException");
        }
    }

    public void testInterruptPreserved() throws IOException {
        try (var model = new LocalModel(PATH, "PRIVATE_BODY", 503)) {
            Thread.currentThread().interrupt();
            try {
                expectFallback(reply(model.url(), Duration.ofSeconds(5)));
                if (!Thread.currentThread().isInterrupted()) throw new AssertionError("中断标记丢失");
            } finally {
                Thread.interrupted();
            }
            model.verify(0, "调用中断");
        }
    }

    private static void expectFallback(String answer) {
        if (!answer.contains("offline-result")) throw new AssertionError("未返回离线结果");
    }
}

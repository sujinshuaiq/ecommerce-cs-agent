package com.csagent;

import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** 仅监听本机，依次返回指定状态码，最后一个状态码可以重复。 */
public final class LocalModel implements AutoCloseable {
    private final HttpServer server;
    private final AtomicInteger calls = new AtomicInteger();
    private final ByteArrayOutputStream log = new ByteArrayOutputStream();
    private final PrintStream original = System.err;
    private final CountDownLatch release = new CountDownLatch(1);
    private volatile boolean retryAfter;

    public LocalModel(String path, String body, int... statuses) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(path, exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                int status = statuses[Math.min(calls.getAndIncrement(), statuses.length - 1)];
                if (retryAfter) exchange.getResponseHeaders().set("Retry-After", "60");
                // null 模拟只到达响应头、响应体一直未完成的情况。
                if (body == null) {
                    exchange.sendResponseHeaders(status, 0);
                    exchange.getResponseBody().flush();
                    try {
                        release.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return;
                }
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        System.setErr(new PrintStream(log, true, StandardCharsets.UTF_8));
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public void sendRetryAfter() {
        retryAfter = true;
    }

    public void verify(int expectedCalls, String marker) {
        String text = log.toString(StandardCharsets.UTF_8);
        if (calls.get() != expectedCalls) throw new AssertionError("请求次数不符合预期");
        if (!text.contains(marker) || text.contains("PRIVATE")) throw new AssertionError("诊断日志缺失或泄露内容");
    }

    @Override
    public void close() {
        System.setErr(original);
        release.countDown();
        server.stop(0);
    }
}

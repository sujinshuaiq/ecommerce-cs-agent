package com.csagent.workflow;

import com.csagent.core.SessionContext;
import com.sun.net.httpserver.HttpServer;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public class ServiceDeskTest {
    public void testLocalTicketSummaryAndReply() throws Exception {
        var inbox = Files.createTempDirectory(Path.of("target"), "desk-test-");
        var desk = new ServiceDesk(inbox, null, null);
        var ctx = new SessionContext();
        ctx.addUserMessage("退货 10001 地址PRIVATE");
        String start = desk.handle(new AgentState("投诉，转人工", ctx));
        check(start.contains("已登记"));
        String id = start.split("工单 ")[1].split("，")[0];
        String summary = Files.readString(inbox.resolve(id + ".txt"));
        check(summary.contains("退换货") && summary.contains("投诉")
                && !summary.contains("PRIVATE") && !summary.contains("10001"));
        check(desk.handle(new AgentState("转人工", ctx)).contains(id));
        check(desk.handle(new AgentState("人工进度", new SessionContext())).contains("尚未转接"));
        Files.writeString(inbox.resolve(id + ".reply"), "已接单");
        check(desk.handle(new AgentState("查看人工回复", ctx)).contains("已接单"));
    }

    public void testRemoteAcknowledgementFailureRetryAndReply() throws Exception {
        var calls = new AtomicInteger();
        var firstPath = new AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/tickets/", exchange -> {
            try (exchange) {
                int n = calls.incrementAndGet();
                String path = exchange.getRequestURI().getPath();
                if (n == 1) firstPath.set(path);
                boolean valid = path.equals(firstPath.get())
                        && "Bearer test-only".equals(exchange.getRequestHeaders().getFirst("Authorization"))
                        && exchange.getRequestMethod().equals(n <= 2 ? "PUT" : "GET")
                        && !new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8).contains("PRIVATE");
                if (!valid) { exchange.sendResponseHeaders(400, -1); return; }
                if (n < 4) { exchange.sendResponseHeaders(n == 1 ? 503 : n == 2 ? 201 : 204, -1); return; }
                byte[] reply = "收到".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, reply.length);
                exchange.getResponseBody().write(reply);
            }
        });
        server.start();
        try {
            var desk = new ServiceDesk(Path.of("target"), "http://127.0.0.1:" + server.getAddress().getPort()
                    + "/tickets", "test-only");
            var ctx = new SessionContext();
            var state = new AgentState("PRIVATE 转人工", ctx);
            check(desk.handle(state).contains("无法确认"));
            check(!state.getTrace().toString().contains("PRIVATE"));
            check(desk.handle(state).contains("已登记"));
            var poll = new AgentState("人工进度", ctx);
            check(desk.handle(poll).contains("等待"));
            check(desk.handle(poll).contains("收到"));
            check(desk.handle(poll).contains("收到") && calls.get() == 4);
        } finally {
            server.stop(0);
        }
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("坐席工单或回执异常");
    }
}

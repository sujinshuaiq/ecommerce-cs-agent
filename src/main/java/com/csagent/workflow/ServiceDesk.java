package com.csagent.workflow;

import com.csagent.core.Intent;
import com.csagent.core.IntentClassifier;
import com.csagent.core.Message;
import com.csagent.core.SessionContext;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 同一会话的转接请求复用工单号。摘要只能包含预定义的业务标签。 */
final class ServiceDesk {
    private static final String FAILED = "暂时无法确认人工工单状态，请稍后重试。";
    private final Map<SessionContext, Ticket> tickets = Collections.synchronizedMap(new WeakHashMap<>());
    private final Path inbox;
    private final String endpoint;
    private final String token;

    private static final class Ticket {
        final String id = UUID.randomUUID().toString();
        final String summary;
        boolean accepted;
        String reply;
        Ticket(String summary) { this.summary = summary; }
    }

    ServiceDesk() {
        this(Path.of(System.getProperty("cs.desk.testDir", "target/desk")),
                System.getenv("CS_DESK_URL"), System.getenv("CS_DESK_TOKEN"));
    }

    ServiceDesk(Path inbox, String endpoint, String token) {
        this.inbox = inbox;
        this.endpoint = endpoint;
        this.token = token;
    }

    String handle(AgentState state) {
        SessionContext ctx = state.getSession();
        boolean poll = state.getUserInput().contains("人工进度") || state.getUserInput().contains("人工回复");
        synchronized (ctx) {
            Ticket ticket = tickets.get(ctx);
            if (poll && ticket == null) return "本会话尚未转接。请先输入「转人工」。";
            if (ticket == null || (!poll && ticket.reply != null)) {
                ticket = new Ticket(summary(ctx, state.getUserInput()));
                tickets.put(ctx, ticket);
            }
            try {
                if (!ticket.accepted) {
                    if (local()) {
                        Files.createDirectories(inbox);
                        Files.writeString(inbox.resolve(ticket.id + ".txt"), ticket.summary,
                                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                    } else {
                        exchange(ticket, true);
                    }
                    ticket.accepted = true;
                    return "正在为您转接人工客服。已登记工单 " + ticket.id
                            + "，可在本会话输入「人工进度」查看回复。";
                }
                if (ticket.reply == null) {
                    String result = local() ? readReply(ticket.id) : exchange(ticket, false);
                    if (!result.isBlank()) ticket.reply = result.strip();
                }
                return ticket.reply == null ? "转接人工客服的工单 " + ticket.id + " 正等待人工回复，请稍后查询。"
                        : "人工客服回复：" + ticket.reply;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                state.addTraceNote("human", "工单请求中断");
            } catch (IOException | ExecutionException | TimeoutException | RuntimeException e) {
                state.addTraceNote("human", "工单请求异常 " + e.getClass().getSimpleName());
            }
            return FAILED;
        }
    }

    private boolean local() {
        return endpoint == null || endpoint.isBlank();
    }

    private String readReply(String id) throws IOException {
        Path reply = inbox.resolve(id + ".reply");
        if (Files.notExists(reply)) return "";
        if (!Files.isRegularFile(reply, LinkOption.NOFOLLOW_LINKS) || Files.size(reply) > 8192) {
            throw new IOException("无效的坐席回复");
        }
        return Files.readString(reply);
    }

    private static class Client {
        static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    }

    private String exchange(Ticket ticket, boolean create)
            throws IOException, InterruptedException, ExecutionException, TimeoutException {
        URI base = URI.create(endpoint);
        boolean loopback = "http".equals(base.getScheme()) && "127.0.0.1".equals(base.getHost());
        if ((!loopback && !"https".equals(base.getScheme())) || base.getUserInfo() != null
                || base.getQuery() != null || base.getFragment() != null || token == null || token.isBlank()) {
            throw new IOException("坐席配置无效");
        }
        var builder = HttpRequest.newBuilder(URI.create(endpoint.replaceFirst("/+$", "") + "/" + ticket.id))
                .timeout(Duration.ofSeconds(4)).header("Authorization", "Bearer " + token);
        if (create) {
            builder.header("Content-Type", "text/plain; charset=utf-8")
                    .PUT(HttpRequest.BodyPublishers.ofString(ticket.summary));
        }
        var future = Client.HTTP.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofString());
        HttpResponse<String> response;
        try {
            response = future.get(4, TimeUnit.SECONDS);
        } catch (InterruptedException | TimeoutException e) {
            future.cancel(true);
            throw e;
        }
        int code = response.statusCode();
        if (create && (code == 200 || code == 201 || code == 204)) return "";
        if (!create && (code == 202 || code == 204)) return "";
        if (!create && code == 200 && response.body().length() <= 2000) return response.body();
        throw new IOException("坐席未回执");
    }

    private static String summary(SessionContext ctx, String input) {
        var topics = new LinkedHashSet<String>();
        var classifier = new IntentClassifier();
        int turns = 0;
        for (Message message : ctx.getHistory()) {
            if ("user".equals(message.getRole())) {
                turns++;
                addTopic(topics, classifier, message.getContent());
            }
        }
        addTopic(topics, classifier, input);
        String reason = input.contains("投诉") ? "投诉" : "主动转接";
        return "转接原因：" + reason + "\n近期话题：" + (topics.isEmpty() ? "待澄清" : String.join("、", topics))
                + "\n近期轮次：" + (turns + 1) + "\n请先核验买家身份，再处理订单。";
    }

    private static void addTopic(LinkedHashSet<String> topics, IntentClassifier classifier, String text) {
        if (text.contains("地址")) topics.add("地址变更");
        if (text.contains("取消订单")) topics.add("取消订单");
        if (text.contains("退款") || text.contains("退货")) topics.add("退换货");
        Intent intent = classifier.classify(text);
        if (intent != Intent.HUMAN && intent != Intent.UNKNOWN && intent != Intent.GREETING
                && !text.matches("(?i)(ORD)?\\d{5,12}")) topics.add(intent.getLabel());
    }
}

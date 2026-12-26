package com.csagent.workflow;

import com.csagent.core.SessionContext;
import com.csagent.data.MockDatabase;
import com.csagent.llm.MockLlmClient;
import com.csagent.rag.HashEmbeddingClient;
import com.csagent.rag.KnowledgeBaseService;
import com.csagent.service.LogisticsService;
import com.csagent.service.RefundService;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

public class RefundConfirmationTest {
    private final AtomicLong now = new AtomicLong();
    private final RefundConfirmation confirmation = new RefundConfirmation(now::get);
    private final SessionContext session = new SessionContext();
    private final RefundService neverSubmit = new RefundService() {
        @Override
        public String applyRefund(String orderNo, String reason) {
            throw new AssertionError("未授权申请进入了写入路径");
        }
    };

    public void testExpiryAtFiveMinutes() {
        confirmation.prepare(new AgentState("", session), "10001", "拍错");
        now.addAndGet(Duration.ofMinutes(5).toNanos());
        expectNoSubmit(session);
    }

    public void testDraftBoundToSessionAndOrder() {
        confirmation.prepare(new AgentState("", session), "10001", "拍错");
        var other = new SessionContext();
        other.setPendingOrderNo("10001");
        expectNoSubmit(other);
        session.setPendingOrderNo("10004");
        expectNoSubmit(session);
    }

    public void testCancellationAndTopicChangesDiscardConfirmation() {
        var kb = new KnowledgeBaseService(new HashEmbeddingClient());
        kb.buildIndex();
        var engine = WorkflowFactory.create(kb, new MockLlmClient());
        for (String interrupt : new String[]{"取消", "不退了", "转人工", "退款多久到账", "查物流",
                "确认退款 10004", "确认退款，转人工", "好的"}) {
            var preview = new AgentState("退款 10001 不喜欢", session, neverSubmit);
            engine.run(preview);
            check(preview.getAnswer().contains("尚未提交"));
            var next = new AgentState(interrupt, session, neverSubmit);
            engine.run(next);
            if (interrupt.contains("转人工")) check(next.getAnswer().contains("转接人工"));
            var replay = new AgentState("确认退款", session, neverSubmit);
            engine.run(replay);
            check(replay.getAnswer().contains("没有有效"));
        }
    }

    public void testOtherBuyerLooksLikeMissingOrder() {
        var service = new RefundService();
        var logistics = new LogisticsService();
        check(MockDatabase.findOrder("10005") == null);
        check(service.applyRefund("10005", "质量问题").replace("10005", "99999")
                .equals(service.applyRefund("99999", "质量问题")));
        check(logistics.queryLogistics("10005").replace("10005", "99999")
                .equals(logistics.queryLogistics("99999")));
        var state = new AgentState("", session);
        confirmation.prepare(state, "10005", "质量问题");
        check(state.getAnswer().contains("未找到") && session.getPendingOrderNo() == null);
        expectNoSubmit(session);
    }

    public void testConcurrentTicketCreationIsIdempotent() {
        long ids = IntStream.range(0, 64).parallel()
                .mapToObj(i -> MockDatabase.createTicket("10002", "测试", "模拟原因", "待审核").ticketId)
                .distinct().count();
        check(ids == 1);
    }

    private void expectNoSubmit(SessionContext ctx) {
        var state = new AgentState("确认退款", ctx);
        check(confirmation.handle(state, neverSubmit));
        check(state.getAnswer().contains("没有有效") && ctx.getPendingOrderNo() == null);
    }

    private static void check(boolean value) {
        if (!value) throw new AssertionError("退款安全校验失败");
    }
}

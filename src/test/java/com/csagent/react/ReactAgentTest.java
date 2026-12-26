package com.csagent.react;

import com.csagent.core.SessionContext;
import com.csagent.core.Intent;
import com.csagent.llm.LlmClient;
import com.csagent.llm.MockLlmClient;
import com.csagent.rag.HashEmbeddingClient;
import com.csagent.rag.KnowledgeBaseService;
import com.csagent.service.LogisticsService;
import com.csagent.service.ProductService;
import com.csagent.service.RefundService;

import java.util.ArrayList;
import java.util.List;

public class ReactAgentTest {
    private ReactAgent newAgent(RefundService refunds) {
        return new ReactAgent(new MockLlmClient(), new ProductService(), new LogisticsService(),
                refunds, new KnowledgeBaseService(new HashEmbeddingClient()));
    }

    public void testRefundFailureIsNotRetried() {
        var refunds = new RefundService() {
            int calls;

            @Override
            public String applyRefund(String orderNo, String reason) {
                calls++;
                throw new IllegalStateException("PRIVATE");
            }
        };
        var trace = new ArrayList<String>();
        var agent = newAgent(refunds);
        var ctx = new SessionContext();
        String preview = agent.run("退货 10001 不喜欢", ctx, trace);
        if (refunds.calls != 0 || !preview.contains("尚未提交")) throw new AssertionError("未经确认执行了退款");
        String result = agent.run("确认退款", ctx, trace);
        agent.run("确认退款", ctx, trace);
        if (refunds.calls != 1 || !result.contains("转人工")) throw new AssertionError("退款失败兜底异常");
        String log = String.join("\n", trace);
        if (!log.contains("IllegalStateException") || log.contains("PRIVATE") || log.contains("10001")) {
            throw new AssertionError("退款失败轨迹脱敏异常");
        }
    }

    public void testLogisticsDetailsOnlyInReply() {
        var trace = new ArrayList<String>();
        String result = newAgent(new RefundService()).run("物流 10002", new SessionContext(), trace);
        String log = String.join("\n", trace);
        if (!result.contains("10002") || !log.contains("query_logistics")
                || log.contains("10002") || log.contains("中通")) {
            throw new AssertionError("物流回复或轨迹脱敏异常");
        }
    }

    public void testPlannerCannotAuthorizeRefund() {
        LlmClient planner = new LlmClient() {
            public String modelName() { return "test"; }
            public String reply(SessionContext ctx, Intent intent, String input, String observation) {
                return "{\"action\":\"apply_refund\",\"args\":{\"order_no\":\"10001\",\"reason\":\"不喜欢\"}}";
            }
            public String answerWithContext(String question, List<String> contexts, List<String> sources) {
                throw new AssertionError("不应检索知识库");
            }
        };
        var refunds = new RefundService() {
            @Override
            public String applyRefund(String orderNo, String reason) {
                throw new AssertionError("模型绕过了用户确认");
            }
        };
        var agent = new ReactAgent(planner, new ProductService(), new LogisticsService(), refunds,
                new KnowledgeBaseService(new HashEmbeddingClient()));
        var ctx = new SessionContext();
        String result = agent.run("查询商品", ctx, new ArrayList<>());
        if (!result.contains("尚未提交") || ctx.getPendingOrderNo() != null) {
            throw new AssertionError("模型伪造了待确认申请");
        }
    }
}

package com.csagent.react;

import com.csagent.core.SessionContext;
import com.csagent.llm.MockLlmClient;
import com.csagent.rag.HashEmbeddingClient;
import com.csagent.rag.KnowledgeBaseService;
import com.csagent.service.LogisticsService;
import com.csagent.service.ProductService;
import com.csagent.service.RefundService;

import java.util.ArrayList;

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
        String result = newAgent(refunds).run("退货 10001", new SessionContext(), trace);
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
}

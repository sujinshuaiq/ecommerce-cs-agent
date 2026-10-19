package com.csagent.workflow;

import com.csagent.core.Intent;
import com.csagent.core.IntentClassifier;
import com.csagent.core.SessionContext.PendingSlot;
import com.csagent.data.MockDatabase;
import com.csagent.service.LogisticsService;
import com.csagent.service.ProductService;
import com.csagent.service.RefundService;

import java.util.List;

/**
 * 售前工具节点：结构化数据走确定性查询，不经过 LLM，零幻觉。
 */
class ProductToolNode implements Node {

    private final ProductService productService;

    ProductToolNode(ProductService productService) {
        this.productService = productService;
    }

    @Override
    public String name() { return "tool_product"; }

    @Override
    public String execute(AgentState state) {
        state.setToolOutput(productService.searchByUserInput(state.getUserInput()));
        return "compose";
    }
}

class LogisticsToolNode implements Node {

    private final IntentClassifier classifier;
    private final LogisticsService logisticsService;

    LogisticsToolNode(IntentClassifier classifier, LogisticsService logisticsService) {
        this.classifier = classifier;
        this.logisticsService = logisticsService;
    }

    @Override
    public String name() { return "tool_logistics"; }

    @Override
    public String execute(AgentState state) {
        String orderNo = classifier.extractOrderNo(state.getUserInput());
        if (orderNo == null) {
            state.getSession().setPendingSlot(PendingSlot.LOGISTICS_WAIT_ORDER_NO);
            state.setAnswer("好的，马上为您查询。请提供您的订单号（5~12 位数字）。");
            return null;
        }
        state.setToolOutput(logisticsService.queryLogistics(orderNo));
        return "compose";
    }
}

class RefundToolNode implements Node {

    private final IntentClassifier classifier;
    private final RefundService refundService;

    RefundToolNode(IntentClassifier classifier, RefundService refundService) {
        this.classifier = classifier;
        this.refundService = refundService;
    }

    @Override
    public String name() { return "tool_refund"; }

    @Override
    public String execute(AgentState state) {
        String input = state.getUserInput();
        String orderNo = classifier.extractOrderNo(input);
        String reason = refundService.extractReason(input);

        if (orderNo == null) {
            state.getSession().setPendingSlot(PendingSlot.REFUND_WAIT_ORDER_NO);
            state.getSession().setPendingOrderNo(null);
            state.setAnswer("可以帮您办理退换货。\n" + RefundService.POLICY + "\n\n请提供需要退换货的订单号：");
            return null;
        }
        if (reason == null) {
            state.getSession().setPendingSlot(PendingSlot.REFUND_WAIT_REASON);
            state.getSession().setPendingOrderNo(orderNo);
            state.setAnswer("收到，订单号 " + orderNo + "。请问您申请退换货的原因是什么呢？"
                    + "（如：质量问题 / 不喜欢 / 拍错了 / 商品破损）");
            return null;
        }
        state.setToolOutput(refundService.applyRefund(orderNo, reason));
        return "compose";
    }
}

/**
 * 工具联查节点：RAG 没命中时的第二道尝试 ——
 * 用户可能口语化地问商品（"那个苹果的手机"）或直接甩了个单号，
 * 依次联查商品工具、物流工具，都查不到才进入兜底。
 */
class JointQueryNode implements Node {

    private final IntentClassifier classifier;
    private final ProductService productService;
    private final LogisticsService logisticsService;

    JointQueryNode(IntentClassifier classifier, ProductService productService, LogisticsService logisticsService) {
        this.classifier = classifier;
        this.productService = productService;
        this.logisticsService = logisticsService;
    }

    @Override
    public String name() { return "joint_query"; }

    @Override
    public String execute(AgentState state) {
        String input = state.getUserInput();

        // 联查 1：订单号 → 物流工具
        String orderNo = classifier.extractOrderNo(input);
        if (orderNo != null && MockDatabase.findOrder(orderNo) != null) {
            state.setIntent(Intent.LOGISTICS);
            state.setToolOutput(logisticsService.queryLogistics(orderNo));
            state.addTraceNote(name(), "联查命中：物流工具");
            return "compose";
        }

        // 联查 2：商品词 → 商品工具
        String keyword = productService.cleanKeyword(input);
        if (!keyword.isEmpty()) {
            List<MockDatabase.Product> hits = productService.fuzzySearch(keyword);
            if (!hits.isEmpty()) {
                state.setIntent(Intent.PRE_SALE);
                state.setToolOutput(productService.searchByUserInput(keyword));
                state.addTraceNote(name(), "联查命中：商品工具（" + hits.size() + " 款）");
                return "compose";
            }
        }

        state.addTraceNote(name(), "联查无结果");
        return "fallback";
    }
}

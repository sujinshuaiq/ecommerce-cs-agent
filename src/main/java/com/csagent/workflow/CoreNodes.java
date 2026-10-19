package com.csagent.workflow;

import com.csagent.core.Intent;
import com.csagent.core.IntentClassifier;
import com.csagent.core.SessionContext.PendingSlot;
import com.csagent.service.LogisticsService;
import com.csagent.service.RefundService;

/**
 * 槽位补全节点：多轮对话状态机的入口。
 * 上一轮缺信息时，本轮输入优先用于补全；用户切换话题则放弃补全、重新识别意图。
 */
class SlotFillNode implements Node {

    private final IntentClassifier classifier;
    private final LogisticsService logisticsService;
    private final RefundService refundService;

    SlotFillNode(IntentClassifier classifier, LogisticsService logisticsService, RefundService refundService) {
        this.classifier = classifier;
        this.logisticsService = logisticsService;
        this.refundService = refundService;
    }

    @Override
    public String name() { return "slot_fill"; }

    @Override
    public String execute(AgentState state) {
        PendingSlot pending = state.getSession().getPendingSlot();
        if (pending == PendingSlot.NONE) return "intent";

        String input = state.getUserInput();
        switch (pending) {
            case LOGISTICS_WAIT_ORDER_NO -> {
                String orderNo = classifier.extractOrderNo(input);
                if (orderNo != null) {
                    state.getSession().clearPending();
                    state.setIntent(Intent.LOGISTICS);
                    state.setToolOutput(logisticsService.queryLogistics(orderNo));
                    return "compose";
                }
                if (classifier.classify(input) == Intent.UNKNOWN) {
                    state.setAnswer("请您提供 5~12 位数字的订单号，我马上为您查询物流。");
                    return null;
                }
            }
            case REFUND_WAIT_ORDER_NO -> {
                String orderNo = classifier.extractOrderNo(input);
                if (orderNo != null) {
                    state.setOrderNo(orderNo);
                    String reason = refundService.extractReason(input);
                    if (reason != null) {
                        state.getSession().clearPending();
                        state.setIntent(Intent.RETURN_EXCHANGE);
                        state.setToolOutput(refundService.applyRefund(orderNo, reason));
                        return "compose";
                    }
                    state.getSession().setPendingSlot(PendingSlot.REFUND_WAIT_REASON);
                    state.getSession().setPendingOrderNo(orderNo);
                    state.setAnswer("收到，订单号 " + orderNo + "。请问您申请退换货的原因是什么呢？"
                            + "（如：质量问题 / 不喜欢 / 拍错了 / 商品破损）");
                    return null;
                }
                if (classifier.classify(input) == Intent.UNKNOWN) {
                    state.setAnswer("请您提供需要退换货的订单号（5~12 位数字）。");
                    return null;
                }
            }
            case REFUND_WAIT_REASON -> {
                String reason = refundService.extractReason(input);
                if (reason != null) {
                    String newOrderNo = classifier.extractOrderNo(input);
                    String orderNo = newOrderNo != null ? newOrderNo : state.getSession().getPendingOrderNo();
                    state.getSession().clearPending();
                    state.setIntent(Intent.RETURN_EXCHANGE);
                    state.setToolOutput(refundService.applyRefund(orderNo, reason));
                    return "compose";
                }
                if (classifier.classify(input) == Intent.UNKNOWN) {
                    state.setAnswer("请问具体是什么原因呢？（如：质量问题 / 不喜欢 / 拍错了 / 商品破损）");
                    return null;
                }
            }
            default -> { }
        }
        // 用户没有补全、而是问了别的 → 放弃补全，重新走意图识别
        state.getSession().clearPending();
        state.addTraceNote(name(), "用户切换话题，放弃槽位补全");
        return "intent";
    }
}

/**
 * 意图识别节点 + 条件路由：决定后续走哪条分支。
 * 结构化数据（商品/物流/退款）走确定性工具；知识类/未知问题走 RAG 检索。
 */
class IntentNode implements Node {

    private final IntentClassifier classifier;

    IntentNode(IntentClassifier classifier) {
        this.classifier = classifier;
    }

    @Override
    public String name() { return "intent"; }

    @Override
    public String execute(AgentState state) {
        Intent intent = classifier.classify(state.getUserInput());
        state.setIntent(intent);
        state.addTraceNote(name(), "识别为「" + intent.getLabel() + "」");
        return switch (intent) {
            case PRE_SALE -> "tool_product";
            case LOGISTICS -> "tool_logistics";
            case RETURN_EXCHANGE -> "tool_refund";
            case FAQ -> "retrieve";
            case GREETING -> "greeting";
            case HUMAN -> "human";
            default -> "retrieve"; // UNKNOWN → 先查知识库，不直接说"不理解"
        };
    }
}

class GreetingNode implements Node {
    @Override
    public String name() { return "greeting"; }

    @Override
    public String execute(AgentState state) {
        state.setAnswer("您好！我是智能客服小E，可以帮您：\n"
                + "1. 售前咨询 —— 商品介绍、价格优惠、库存查询\n"
                + "2. 物流查询 —— 输入「查物流 + 订单号」\n"
                + "3. 退换货 —— 输入「退货/换货 + 订单号」\n"
                + "4. 政策咨询 —— 退货政策、运费、发票、价保、积分等\n"
                + "请问有什么可以帮您？");
        return null;
    }
}

class HumanNode implements Node {
    @Override
    public String name() { return "human"; }

    @Override
    public String execute(AgentState state) {
        state.setAnswer("正在为您转接人工客服，请稍候……（当前排队 2 人）您的问题我已同步给人工客服，无需重复描述。");
        return null;
    }
}

/**
 * 兜底节点：RAG 无命中、工具联查也无结果 —— 无依据不回答。
 * 给出澄清引导，而不是让模型自由发挥（防幻觉的最后一道闸）。
 */
class FallbackNode implements Node {
    @Override
    public String name() { return "fallback"; }

    @Override
    public String execute(AgentState state) {
        state.setAnswer("抱歉，这个问题超出了我目前能准确回答的范围。为了不给您错误信息，建议您：\n"
                + "1. 换个说法描述您的问题（如商品名、订单号）\n"
                + "2. 咨询商品、物流、退换货、政策类问题\n"
                + "3. 输入「转人工」，由人工客服为您解答");
        return null;
    }
}

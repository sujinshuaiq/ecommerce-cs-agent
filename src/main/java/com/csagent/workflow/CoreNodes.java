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
    private final RefundConfirmation confirmation;
    private final OrderActions orders = new OrderActions(System::nanoTime);

    SlotFillNode(IntentClassifier classifier, LogisticsService logisticsService, RefundService refundService) {
        this(classifier, logisticsService, refundService, new RefundConfirmation(System::nanoTime));
    }

    SlotFillNode(IntentClassifier classifier, LogisticsService logisticsService, RefundService refundService,
                 RefundConfirmation confirmation) {
        this.classifier = classifier;
        this.logisticsService = logisticsService;
        this.refundService = refundService;
        this.confirmation = confirmation;
    }

    @Override
    public String name() { return "slot_fill"; }

    @Override
    public String execute(AgentState state) {
        RefundService service = state.refundService == null ? refundService : state.refundService;
        if (confirmation.handle(state, service)) {
            orders.discard(state.getSession());
            return null;
        }
        if (orders.handle(state, classifier)) return null;
        if (state.getUserInput().startsWith("确认退款")) {
            state.getSession().clearPending();
            state.setIntent(classifier.classify(state.getUserInput()));
            if (state.getIntent() == Intent.HUMAN || state.getIntent() == Intent.FAQ) return "intent";
            state.setAnswer("确认内容不匹配，未提交。请重新提供退款订单和原因。");
            return null;
        }
        PendingSlot pending = state.getSession().getPendingSlot();
        if (pending == PendingSlot.NONE && state.refundService != null) {
            // ReAct 仅委托受控操作，其余输入回到原规划器。
            Intent intent = classifier.classify(state.getUserInput());
            if (intent != Intent.RETURN_EXCHANGE && intent != Intent.HUMAN) return null;
        }
        if (pending != PendingSlot.NONE) {
            Intent intent = classifier.classify(state.getUserInput());
            state.setIntent(intent);
            if (intent == Intent.HUMAN || intent == Intent.FAQ) {
                state.getSession().clearPending();
                state.addTraceNote(name(), "转人工或咨询政策，结束槽位补全");
                return "intent";
            }
        }
        return switch (pending) {
            case NONE -> "intent";
            case LOGISTICS_WAIT_ORDER_NO -> fillLogisticsOrder(state);
            case REFUND_WAIT_ORDER_NO -> fillRefundOrder(state);
            case REFUND_WAIT_REASON -> fillRefundReason(state);
        };
    }

    private String fillLogisticsOrder(AgentState state) {
        String orderNo = classifier.extractOrderNo(state.getUserInput());
        if (orderNo == null) {
            return repromptOrSwitchTopic(state, "请您提供 5~12 位数字的订单号，我马上为您查询物流。");
        }
        state.getSession().clearPending();
        state.setIntent(Intent.LOGISTICS);
        state.setToolOutput(logisticsService.queryLogistics(orderNo));
        return "compose";
    }

    private String fillRefundOrder(AgentState state) {
        String input = state.getUserInput();
        String orderNo = classifier.extractOrderNo(input);
        if (orderNo == null) {
            return repromptOrSwitchTopic(state, "请您提供需要退换货的订单号（5~12 位数字）。");
        }
        state.setOrderNo(orderNo);
        return confirmation.prepare(state, orderNo, refundService.extractReason(input));
    }

    private String fillRefundReason(AgentState state) {
        String input = state.getUserInput();
        String reason = refundService.extractReason(input);
        if (reason == null) {
            return repromptOrSwitchTopic(state, "请问具体是什么原因呢？（如：质量问题 / 不喜欢 / 拍错了 / 商品破损）");
        }
        String newOrderNo = classifier.extractOrderNo(input);
        String orderNo = newOrderNo != null ? newOrderNo : state.getSession().getPendingOrderNo();
        return confirmation.prepare(state, orderNo, reason);
    }

    private String repromptOrSwitchTopic(AgentState state, String prompt) {
        if (state.getIntent() == Intent.UNKNOWN) {
            state.setAnswer(prompt);
            return null;
        }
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
        Intent intent = state.getIntent() == Intent.UNKNOWN
                ? classifier.classify(state.getUserInput()) : state.getIntent();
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
    private final ServiceDesk desk = new ServiceDesk();

    @Override
    public String name() { return "human"; }

    @Override
    public String execute(AgentState state) {
        state.setAnswer(desk.handle(state));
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

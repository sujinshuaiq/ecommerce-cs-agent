package com.csagent.workflow;

import com.csagent.core.SessionContext;
import com.csagent.data.MockDatabase;
import com.csagent.service.RefundService;

import java.time.Duration;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.LongSupplier;

/** 只接受同一会话下一轮的明确确认。放弃的会话可随弱键一起回收。 */
final class RefundConfirmation {
    private record Draft(String orderNo, String reason, long created) {}

    private final Map<SessionContext, Draft> drafts = Collections.synchronizedMap(new WeakHashMap<>());
    private final LongSupplier clock;

    RefundConfirmation(LongSupplier clock) {
        this.clock = clock;
    }

    String prepare(AgentState state, String orderNo, String reason) {
        SessionContext session = state.getSession();
        session.clearPending();
        if (MockDatabase.findOrder(orderNo) == null) {
            state.setAnswer("未找到可操作的订单，请核对订单号和当前账号。");
            return null;
        }
        if (reason == null) {
            session.setPendingSlot(SessionContext.PendingSlot.REFUND_WAIT_REASON);
            session.setPendingOrderNo(orderNo);
            state.setAnswer("收到，订单号 " + orderNo + "。请问您申请退换货的原因是什么呢？"
                    + "（如：质量问题 / 不喜欢 / 拍错了 / 商品破损）");
            return null;
        }
        session.setPendingOrderNo(orderNo);
        drafts.put(session, new Draft(orderNo, reason, clock.getAsLong()));
        state.setAnswer("请核对退款申请：订单 " + orderNo + "，原因「" + reason
                + "」。尚未提交。请在 5 分钟内直接回复「确认退款」或「取消」。");
        return null;
    }

    boolean handle(AgentState state, RefundService service) {
        SessionContext session = state.getSession();
        String input = state.getUserInput().trim();
        // 调工具前先消费确认，重复消息、异常和改口均不能重放。
        Draft draft = drafts.remove(session);
        boolean valid = draft != null && draft.orderNo().equals(session.getPendingOrderNo())
                && clock.getAsLong() - draft.created() < Duration.ofMinutes(5).toNanos();
        if (draft != null) session.clearPending();
        if (input.equals("取消") || input.equals("取消退款") || input.equals("不退了")) {
            session.clearPending();
            state.setAnswer("已结束本次操作，未提交新申请。已提交的工单不会撤销。");
            return true;
        }
        if (input.equals("确认退款")) {
            session.clearPending();
            if (!valid || MockDatabase.findOrder(draft.orderNo()) == null) {
                state.setAnswer("没有有效的待确认申请，请重新提供退款订单和原因。");
            } else {
                state.setAnswer(service.applyRefund(draft.orderNo(), draft.reason()));
            }
            return true;
        }
        return false;
    }
}

package com.csagent.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 会话上下文：保存多轮对话历史 + 槽位填充（Slot Filling）状态。
 * 当用户没有一次性提供订单号/退货原因时，Agent 进入"待补全"状态，
 * 下一轮用户输入优先用于补全缺失槽位，而不是重新做意图识别。
 */
public class SessionContext {

    /** 待补全的槽位类型 */
    public enum PendingSlot {
        NONE,
        LOGISTICS_WAIT_ORDER_NO,   // 物流查询：等用户给订单号
        REFUND_WAIT_ORDER_NO,      // 退换货：等用户给订单号
        REFUND_WAIT_REASON         // 退换货：等用户给原因
    }

    private final List<Message> history = new ArrayList<>();
    private PendingSlot pendingSlot = PendingSlot.NONE;
    /** 已收集到的订单号（退换货流程中先拿到订单号、再等原因时使用） */
    private String pendingOrderNo;

    private static final int MAX_HISTORY = 20; // 只保留最近 20 条，防止上下文无限膨胀

    public void addUserMessage(String content) {
        add(new Message("user", content));
    }

    public void addAssistantMessage(String content) {
        add(new Message("assistant", content));
    }

    private void add(Message m) {
        history.add(m);
        if (history.size() > MAX_HISTORY) {
            history.remove(0);
        }
    }

    public List<Message> getHistory() {
        return Collections.unmodifiableList(history);
    }

    public PendingSlot getPendingSlot() {
        return pendingSlot;
    }

    public void setPendingSlot(PendingSlot pendingSlot) {
        this.pendingSlot = pendingSlot;
    }

    public String getPendingOrderNo() {
        return pendingOrderNo;
    }

    public void setPendingOrderNo(String pendingOrderNo) {
        this.pendingOrderNo = pendingOrderNo;
    }

    public void clearPending() {
        this.pendingSlot = PendingSlot.NONE;
        this.pendingOrderNo = null;
    }
}

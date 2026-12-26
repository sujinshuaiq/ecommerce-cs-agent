package com.csagent.service;

import com.csagent.data.MockDatabase;
import com.csagent.data.MockDatabase.Order;
import com.csagent.data.MockDatabase.OrderStatus;
import com.csagent.data.MockDatabase.RefundTicket;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 退换货工具：售后政策说明 + 退换货申请受理。
 * 对应 Agent 的 Function Calling 工具 apply_refund。
 *
 * 业务规则（模拟真实电商售后规则）：
 * 1. 未发货（PAID）：支持仅退款，系统自动审核通过；
 * 2. 运输中（SHIPPED）：建议拒收，或签收后走退货退款流程；
 * 3. 已签收（DELIVERED）：签收后 7 天内可申请退货退款，超时拒绝；
 * 4. 已有售后工单的订单：不重复创建。
 */
public class RefundService {

    public static final String POLICY = """
            售后政策：
            1. 支持七天无理由退货（自签收次日起 7 天内，商品完好不影响二次销售）；
            2. 商品质量问题 15 天内可换货，运费由商家承担；
            3. 未发货订单可申请仅退款，1-3 个工作日原路退回；
            4. 生鲜/定制类商品不支持无理由退货。""";

    private static final List<String> REASON_WORDS = List.of(
            "质量问题", "质量有问题", "质量不好", "质量", "不喜欢", "拍错", "买错", "破损", "少件", "发错",
            "不想要", "七天无理由", "7天无理由");

    /** 从用户输入中抽取退货原因；未识别到返回 null */
    public String extractReason(String userInput) {
        if (userInput == null) return null;
        for (String w : REASON_WORDS) {
            if (userInput.contains(w)) return w;
        }
        return null;
    }

    /**
     * 受理退换货申请。
     *
     * @param orderNo 订单号
     * @param reason  申请原因
     * @return 受理结果（自然语言，交给 LLM 组织回复）
     */
    public String applyRefund(String orderNo, String reason) {
        Order order = MockDatabase.findOrder(orderNo);
        if (order == null) {
            return "未查询到订单号 " + orderNo + " 的订单，请核对订单号后重试。";
        }
        synchronized (order) {
            return submit(order, reason);
        }
    }

    private String submit(Order order, String reason) {
        String orderNo = order.orderNo;
        RefundTicket existing = MockDatabase.findTicketByOrder(orderNo);
        if (existing != null) {
            return "该订单已存在售后工单 " + existing.ticketId + "（" + existing.type
                    + "，当前状态：" + existing.status + "），无需重复申请，我们会尽快处理。";
        }

        switch (order.status) {
            case PAID -> {
                RefundTicket t = MockDatabase.createTicket(orderNo, "仅退款（未发货）", reason, "审核通过，退款中");
                order.status = OrderStatus.REFUNDED;
                return "已为您办理仅退款，工单号：" + t.ticketId
                        + "\n订单尚未发货，退款将在 1-3 个工作日内原路退回您的支付账户。";
            }
            case SHIPPED -> {
                return "您的订单正在运输途中，暂时无法直接退款。您可以选择：\n"
                        + "1. 快递派送时直接拒收，货物退回后 1-3 个工作日自动退款；\n"
                        + "2. 签收后再申请七天无理由退货。需要我帮您登记拦截退回吗？";
            }
            case DELIVERED -> {
                long days = Duration.between(order.deliveredAt, LocalDateTime.now()).toDays();
                boolean qualityIssue = reason != null && reason.contains("质量");
                if (days > 7 && !qualityIssue) {
                    return "很抱歉，该订单已签收 " + days + " 天，超出七天无理由退货期限，无法受理退货申请。"
                            + "如商品存在质量问题，请提供照片/视频凭证，我为您转人工客服核实处理。";
                }
                RefundTicket t = MockDatabase.createTicket(orderNo, "退货退款", reason, "待审核");
                return "已为您提交退货退款申请，工单号：" + t.ticketId
                        + "\n申请原因：" + reason
                        + "\n审核通过后快递将上门取件（预计 24 小时内与您联系），退款将在商家收货验货后 1-3 个工作日原路退回。";
            }
            case REFUNDED -> {
                return "该订单已完成退款，无需再次申请。如有疑问可为您转人工客服。";
            }
            default -> {
                return "订单状态异常，已为您转人工客服处理。";
            }
        }
    }
}

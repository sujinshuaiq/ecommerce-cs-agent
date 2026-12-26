package com.csagent.service;

import com.csagent.data.MockDatabase;
import com.csagent.data.MockDatabase.Order;
import com.csagent.data.MockDatabase.OrderStatus;

/**
 * 物流查询工具：根据订单号查询物流状态与轨迹。
 * 对应 Agent 的 Function Calling 工具 query_logistics。
 */
public class LogisticsService {

    public String queryLogistics(String orderNo) {
        Order order = MockDatabase.findOrder(orderNo);
        if (order == null) {
            return "未查询到订单号 " + orderNo + " 的订单，请核对订单号后重试；如确认无误，可为您转人工核实。";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("订单号：").append(order.orderNo).append("\n");
        // 与退款写入使用相同的订单锁，整条回复使用一次读取的状态。
        OrderStatus status;
        synchronized (order) {
            status = order.status;
        }
        switch (status) {
            case PAID -> sb.append("状态：已付款，仓库正在拣货打包，预计 24 小时内发货。");
            case SHIPPED, DELIVERED -> {
                sb.append("承运商：").append(order.expressCompany)
                  .append("，运单号：").append(order.trackingNo).append("\n")
                  .append("状态：").append(status == OrderStatus.DELIVERED ? "已签收" : "运输中").append("\n")
                  .append("最新轨迹：\n");
                for (String t : order.traces) {
                    sb.append("  · ").append(t).append("\n");
                }
            }
            case REFUNDED -> sb.append("状态：该订单已退款关闭。");
        }
        return sb.toString().trim();
    }
}

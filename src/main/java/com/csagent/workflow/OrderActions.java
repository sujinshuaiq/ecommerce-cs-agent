package com.csagent.workflow;

import com.csagent.core.Intent;
import com.csagent.core.IntentClassifier;
import com.csagent.core.SessionContext;
import com.csagent.data.MockDatabase;
import com.csagent.data.MockDatabase.Order;
import com.csagent.data.MockDatabase.OrderStatus;

import java.time.Duration;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/** 订单自助操作只使用本地可信数据，不将地址交给模型。 */
final class OrderActions {
    private enum Task { PROGRESS, CANCEL, CHANGE, VIEW }
    private record Step(Task task, String number, String address, long time) {}
    private static final long TTL = Duration.ofMinutes(5).toNanos();
    private static final Pattern STATUS = Pattern.compile(
            "(退款|退货|售后|工单).{0,8}(进度|状态|到哪了|退了吗|处理到哪|成功了吗)"
                    + "|查(?:询)?(?:一下)?(?:我的)?(?:退款|售后|工单)(?:\\s*(?i:ORD)?\\d{5,12})?$");
    private static final Pattern CANCEL = Pattern.compile("取消(?:这笔|我的|该)?订单|撤销订单|订单.{0,15}取消");
    private static final Pattern CHANGE = Pattern.compile("(?:改|修改|更改|变更|换)(?:一下)?(?:收货|配送)?地址|地址改成");
    private static final Pattern VIEW = Pattern.compile("查(?:看|询)?(?:收货|配送)?地址");
    private static final Pattern NUMBER = Pattern.compile("(?i)(?:ORD)?\\d{5,12}");
    private static final Pattern ADDRESS = Pattern.compile(
            "[\\p{IsHan}A-Za-z0-9 -]{2,30}[市县区州][\\p{IsHan}A-Za-z0-9 -]{3,80}(?:路|街|巷|道|村|镇|小区)[\\p{IsHan}A-Za-z0-9 -]{1,40}");
    private static final Pattern PHONE = Pattern.compile("\\d{7,}");
    private static final String MISSING = "未找到可操作的订单，请核对订单号和当前账号。";
    private static final String ADDRESS_PROMPT = "请单独输入新收货地址，包含市区、街道和门牌号，不含姓名或电话。";
    // 模拟履约系统，跨会话保留。同一订单的修改和退款共用订单锁。
    private static final Map<Order, String> ADDRESSES = new ConcurrentHashMap<>();
    private final Map<SessionContext, Step> steps = Collections.synchronizedMap(new WeakHashMap<>());
    private final LongSupplier clock;

    OrderActions(LongSupplier clock) {
        this.clock = clock;
    }

    void discard(SessionContext session) {
        steps.remove(session);
    }

    boolean handle(AgentState state, IntentClassifier classifier) {
        String input = state.getUserInput().trim();
        SessionContext session = state.getSession();
        Step previous = steps.remove(session);
        if (classifier.classify(input) == Intent.HUMAN) return false;
        Task task = detect(input);
        boolean confirm = input.startsWith("确认取消") || input.startsWith("确认改址") || input.startsWith("确认修改地址");
        boolean expired = previous != null && clock.getAsLong() - previous.time() >= TTL;
        if (confirm) {
            session.clearPending();
            state.setAnswer(expired || previous == null ? "没有有效的待确认操作，请重新发起。" : commit(previous, input));
            return true;
        }
        String number = classifier.extractOrderNo(input);
        String address = null;
        if (task == null && previous != null && previous.number() == null && NUMBER.matcher(input).matches()) {
            task = previous.task();
        } else if (task == null && previous != null && previous.task() == Task.CHANGE
                && previous.number() != null && previous.address() == null
                && (classifier.classify(input) == Intent.UNKNOWN || ADDRESS.matcher(input).matches() || PHONE.matcher(input).find())) {
            task = Task.CHANGE;
            number = previous.number();
            address = input;
        }
        if (task == null && ADDRESS.matcher(input).matches()) {
            session.clearPending();
            state.addTraceNote("order", Task.CHANGE.name());
            state.setAnswer("未匹配到待填写地址的订单，请先输入「改地址 + 订单号」。");
            return true;
        }
        if (task == null) return false;
        session.clearPending();
        state.addTraceNote("order", task.name());
        if (expired && detect(input) == null) {
            state.setAnswer("操作已过期，请重新发起。");
            return true;
        }
        if (number == null) {
            remember(session, task, null, null);
            state.setAnswer("请提供需要操作的订单号（5~12 位数字）。");
            return true;
        }
        Order order = MockDatabase.findOrder(number);
        if (order == null) {
            state.setAnswer(MISSING);
            return true;
        }
        if (task == Task.CHANGE && address == null) {
            String suffix = input.substring(input.indexOf(number) + number.length())
                    .replaceFirst("^[，,：: ]*(?:新地址|改成|改为)?[，,：: ]*", "").trim();
            if (ADDRESS.matcher(suffix).matches()) address = suffix;
        }
        synchronized (order) {
            state.setAnswer(prepare(session, task, order, address));
        }
        return true;
    }

    private Task detect(String input) {
        if (STATUS.matcher(input).find()) return Task.PROGRESS;
        if (VIEW.matcher(input).find()) return Task.VIEW;
        if (CHANGE.matcher(input).find()) return Task.CHANGE;
        if (CANCEL.matcher(input).find()) return Task.CANCEL;
        return null;
    }

    private void remember(SessionContext session, Task task, String number, String address) {
        steps.put(session, new Step(task, number, address, clock.getAsLong()));
    }

    private String prepare(SessionContext session, Task task, Order order, String address) {
        String number = order.orderNo;
        var ticket = MockDatabase.findTicketByOrder(number);
        if (task == Task.PROGRESS) {
            return ticket == null ? "该订单暂无售后工单。如需办理，请说明退款原因。"
                    : "售后工单 " + ticket.ticketId + "，类型：" + ticket.type + "，当前状态：" + ticket.status + "。";
        }
        if (task == Task.VIEW) {
            String current = ADDRESSES.get(order);
            return current == null ? "该模拟订单尚未登记新地址。" : "当前收货地址：" + mask(current);
        }
        if (order.status != OrderStatus.PAID || ticket != null) {
            return "仅已付款、未发货且未办理售后的订单支持取消或改址。本次未修改订单。";
        }
        if (task == Task.CHANGE && (address == null || !ADDRESS.matcher(address).matches() || PHONE.matcher(address).find())) {
            remember(session, task, number, null);
            return ADDRESS_PROMPT;
        }
        remember(session, task, number, address);
        String action = task == Task.CANCEL ? "取消订单并原路退款" : "修改收货地址为 " + mask(address);
        String command = task == Task.CANCEL ? "确认取消订单" : "确认改址";
        return "订单 " + number + "，拟" + action + "。尚未执行。请在 5 分钟内下一轮回复「" + command + "」或「取消」。";
    }

    private String commit(Step step, String input) {
        boolean cancel = step.task() == Task.CANCEL && input.equals("确认取消订单");
        boolean change = step.task() == Task.CHANGE && step.address() != null
                && (input.equals("确认改址") || input.equals("确认修改地址"));
        if ((!cancel && !change) || step.number() == null) return "未匹配到待确认操作，本次未修改订单。";
        Order order = MockDatabase.findOrder(step.number());
        if (order == null) return MISSING;
        synchronized (order) {
            if (order.status != OrderStatus.PAID || MockDatabase.findTicketByOrder(order.orderNo) != null) {
                return "订单状态已变化，本次未修改订单。";
            }
            if (cancel) {
                var ticket = MockDatabase.createTicket(order.orderNo, "取消订单", "买家取消", "审核通过，退款中");
                order.status = OrderStatus.REFUNDED;
                return "订单已取消，原路退款处理中。售后工单 " + ticket.ticketId + "。";
            }
            ADDRESSES.put(order, step.address());
            return "收货地址已更新为 " + mask(step.address()) + "。";
        }
    }

    private static String mask(String address) {
        return address.substring(0, 3) + "***" + address.substring(address.length() - 2);
    }
}

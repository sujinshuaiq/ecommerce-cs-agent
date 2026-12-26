package com.csagent.data;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 内存 Mock 数据库：模拟电商的商品库 / 订单库 / 售后工单库。
 * 生产环境替换为真实的商品中心、订单中心、售后中台 RPC 调用即可，
 * Service 层接口保持不变。
 */
public class MockDatabase {

    // ---------------- 商品 ----------------
    public static class Product {
        public final String sku;
        public final String name;
        public final double price;
        public final int stock;
        public final String promotion;
        public final String description;
        /** 别名/俗称：用于模糊检索，如「苹果」→ iPhone 18 */
        public final List<String> aliases;

        public Product(String sku, String name, double price, int stock,
                       String promotion, String description, List<String> aliases) {
            this.sku = sku;
            this.name = name;
            this.price = price;
            this.stock = stock;
            this.promotion = promotion;
            this.description = description;
            this.aliases = aliases;
        }
    }

    // ---------------- 订单 ----------------
    public enum OrderStatus { PAID, SHIPPED, DELIVERED, REFUNDED }

    public static class Order {
        public final String orderNo;
        public final String sku;
        public OrderStatus status;
        public final String expressCompany;
        public final String trackingNo;
        public final LocalDateTime deliveredAt; // 签收时间，仅 DELIVERED 有值
        public final List<String> traces;       // 物流轨迹

        public Order(String orderNo, String sku, OrderStatus status,
                     String expressCompany, String trackingNo,
                     LocalDateTime deliveredAt, List<String> traces) {
            this.orderNo = orderNo;
            this.sku = sku;
            this.status = status;
            this.expressCompany = expressCompany;
            this.trackingNo = trackingNo;
            this.deliveredAt = deliveredAt;
            this.traces = traces;
        }
    }

    // ---------------- 售后工单 ----------------
    public static class RefundTicket {
        public final String ticketId;
        public final String orderNo;
        public final String type;    // 退货退款 / 仅退款（未发货）
        public final String reason;
        public String status;

        public RefundTicket(String ticketId, String orderNo, String type, String reason, String status) {
            this.ticketId = ticketId;
            this.orderNo = orderNo;
            this.type = type;
            this.reason = reason;
            this.status = status;
        }
    }

    // 单买家 CLI 演示。买家由启动环境指定，不接受消息或模型传入的身份。
    private static final String BUYER = System.getenv().getOrDefault("CS_DEMO_BUYER", "demo-a");
    private static final Map<String, String> OWNERS = Map.of(
            "10001", "demo-a", "10002", "demo-a", "10003", "demo-a", "10004", "demo-a",
            "10005", "demo-b", "10006", "demo-a");
    private static final Map<String, Product> PRODUCTS = new LinkedHashMap<>();
    private static final Map<String, Order> ORDERS = new LinkedHashMap<>();
    private static final Map<String, RefundTicket> REFUND_TICKETS = new ConcurrentHashMap<>();
    private static final AtomicInteger refundSeq = new AtomicInteger(100);

    static {
        // ---- 数码影音 ----
        PRODUCTS.put("P1001", new Product("P1001", "无线蓝牙耳机 Pro", 199.0, 86,
                "满 299 减 30，赠原装保护套", "蓝牙 5.3，主动降噪，续航 30 小时，一年质保",
                List.of("耳机", "蓝牙耳机", "降噪耳机", "无线耳机", "蓝牙耳机pro")));
        PRODUCTS.put("P1002", new Product("P1002", "机械键盘 K87", 329.0, 42,
                "今日下单立减 20", "87 键，热插拔轴体，RGB 背光，两年质保",
                List.of("键盘", "机械键盘", "k87")));
        PRODUCTS.put("P1004", new Product("P1004", "65W 氮化镓充电器", 129.0, 200,
                "第二件半价", "双口快充，支持 PD/QC 协议，18 个月质保",
                List.of("充电器", "氮化镓", "快充", "充电头", "65w")));
        PRODUCTS.put("P1005", new Product("P1005", "无线鼠标 M2", 79.0, 350,
                "满 99 包邮", "2.4G/蓝牙双模，静音微动，续航 6 个月",
                List.of("鼠标", "无线鼠标", "m2")));
        PRODUCTS.put("P1006", new Product("P1006", "智能音箱 S1", 249.0, 66,
                "购机赠 3 个月音乐会员", "360° 环绕声场，支持语音助手，蓝牙/WiFi 双连接",
                List.of("音箱", "音响", "智能音箱", "s1")));

        // ---- 手机 / 平板 ----
        PRODUCTS.put("P2001", new Product("P2001", "iPhone 18", 5999.0, 120,
                "以旧换新最高抵 800 元，12 期免息", "6.3 英寸 ProMotion 屏，A19 芯片，4800 万像素主摄",
                List.of("苹果", "苹果手机", "iphone", "iphone18", "苹果18", "爱疯")));
        PRODUCTS.put("P2002", new Product("P2002", "iPhone 18 Pro", 7999.0, 45,
                "24 期免息，赠 MagSafe 充电器", "6.9 英寸超视网膜屏，A19 Pro 芯片，钛金属机身，潜望长焦",
                List.of("苹果pro", "iphone18pro", "18pro", "iphone pro")));
        PRODUCTS.put("P2003", new Product("P2003", "Mate 70 智能手机", 5499.0, 88,
                "下单立减 200，赠原装耳机", "6.7 英寸绿洲护眼屏，麒麟芯片，红枫影像系统",
                List.of("华为", "华为手机", "mate70", "mate 70")));
        PRODUCTS.put("P2004", new Product("P2004", "iPad Air 11 英寸", 4799.0, 73,
                "教育优惠立减 400", "M3 芯片，支持 Apple Pencil Pro，Liquid 视网膜屏",
                List.of("平板", "ipad", "ipadair", "平板电脑", "苹果平板")));

        // ---- 生活家电 ----
        PRODUCTS.put("P1003", new Product("P1003", "316 不锈钢保温杯", 89.0, 0,
                "无（暂时缺货）", "500ml，保温 12 小时，预计 3 天后补货",
                List.of("保温杯", "杯子", "水杯", "保温水杯")));
        PRODUCTS.put("P1007", new Product("P1007", "27 英寸 4K 显示器", 1599.0, 38,
                "晒单返 50 元 E 卡", "4K 分辨率，99% sRGB，支持 Type-C 一线连，三年质保",
                List.of("显示器", "4k显示器", "显示屏", "27寸显示器")));

        // ---- 订单 ----
        ORDERS.put("10001", new Order("10001", "P1001", OrderStatus.DELIVERED,
                "顺丰速运", "SF13800000001", LocalDateTime.now().minusDays(2),
                List.of("09-24 10:05 快件已到达【杭州转运中心】",
                        "09-25 08:12 快件已到达【上海浦东派送点】",
                        "09-25 14:30 正在派送，派送员：张师傅 138****0001",
                        "09-25 16:02 已签收，签收人：本人")));
        ORDERS.put("10002", new Order("10002", "P1002", OrderStatus.SHIPPED,
                "中通快递", "ZT75700000002", null,
                List.of("09-27 20:11 商家已发货",
                        "09-28 06:40 快件已到达【广州转运中心】",
                        "09-29 09:15 运输中，下一站【深圳转运中心】")));
        ORDERS.put("10003", new Order("10003", "P1001", OrderStatus.DELIVERED,
                "顺丰速运", "SF13800000003", LocalDateTime.now().minusDays(12),
                List.of("09-15 11:20 已签收，签收人：快递柜")));
        ORDERS.put("10004", new Order("10004", "P1004", OrderStatus.PAID,
                null, null, null, new ArrayList<>()));
        ORDERS.put("10006", new Order("10006", "P1002", OrderStatus.PAID,
                null, null, null, List.of()));
        ORDERS.put("10005", new Order("10005", "P2001", OrderStatus.SHIPPED,
                "顺丰速运", "SF13800000005", null,
                List.of("09-29 15:02 商家已发货",
                        "09-30 03:26 快件已到达【北京转运中心】")));
    }

    public static Product findProductBySku(String sku) {
        return PRODUCTS.get(sku);
    }

    public static List<Product> allProducts() {
        return new ArrayList<>(PRODUCTS.values());
    }

    public static Order findOrder(String orderNo) {
        return orderNo != null && BUYER.equals(OWNERS.get(orderNo)) ? ORDERS.get(orderNo) : null;
    }

    public static RefundTicket findTicketByOrder(String orderNo) {
        return findOrder(orderNo) == null ? null : REFUND_TICKETS.get(orderNo);
    }

    public static RefundTicket createTicket(String orderNo, String type, String reason, String status) {
        if (findOrder(orderNo) == null) throw new IllegalArgumentException("订单不可用");
        return REFUND_TICKETS.computeIfAbsent(orderNo, key ->
                new RefundTicket("RTN" + refundSeq.incrementAndGet(), key, type, reason, status));
    }
}

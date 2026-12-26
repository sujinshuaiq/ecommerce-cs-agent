package com.csagent.core;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 意图分类器（规则版）。
 *
 * 设计说明：
 * - 生产环境通常由 LLM 做意图识别（few-shot prompt 或 function calling），
 *   这里提供关键词打分的兜底实现，保证离线可运行；
 * - 关键词命中即累计权重分，得分最高者胜出；
 * - 转人工优先级最高，任何轮次命中都直接转人工。
 */
public class IntentClassifier {

    /** 意图 -> 关键词表（前面的词权重更高） */
    private static final Map<Intent, List<String>> KEYWORDS = new EnumMap<>(Intent.class);

    static {
        KEYWORDS.put(Intent.HUMAN, List.of(
                "转人工", "人工客服", "人工服务", "真人", "投诉", "找客服", "人工进度", "人工回复"));
        KEYWORDS.put(Intent.RETURN_EXCHANGE, List.of(
                "退货", "换货", "退款", "退换", "七天无理由", "7天无理由", "返修", "不要了", "退掉", "能退", "可以退"));
        KEYWORDS.put(Intent.LOGISTICS, List.of(
                "物流", "快递", "到哪了", "什么时候到", "发货了吗", "发货没", "单号", "配送", "签收", "什么时候发", "几天到"));
        KEYWORDS.put(Intent.PRE_SALE, List.of(
                "多少钱", "价格", "优惠", "促销", "打折", "优惠券", "有货吗", "有没有", "库存", "推荐",
                "有卖", "卖吗", "能买到", "参数", "规格", "保修", "正品", "质量怎么样", "有什么颜色", "包邮",
                "哪个", "哪款", "对比", "区别", "比较", "怎么样", "好不好", "介绍", "了解",
                "预算", "差价", "帮我选", "怎么选", "vs", "谁便宜", "元以内", "不超过"));
        KEYWORDS.put(Intent.GREETING, List.of(
                "你好", "您好", "在吗", "hi", "hello", "嗨", "早上好", "晚上好"));
        KEYWORDS.put(Intent.FAQ, List.of(
                "发票", "运费", "包邮吗", "价保", "价格保护", "积分", "会员", "支付方式",
                "怎么支付", "修改地址", "改地址", "验货", "拒收", "优惠券怎么用", "到货提醒", "发货时间"));
    }

    private static final Pattern ORDER_NO_PATTERN =
            Pattern.compile("(?<![A-Za-z0-9])(?:ORD)?(\\d{5,12})(?![A-Za-z0-9])", Pattern.CASE_INSENSITIVE);
    private static final List<String> REFUND_TIMING = List.of("多久", "几天", "什么时候", "时效", "退到哪里");
    private static final Pattern RETURN_ELIGIBILITY =
            Pattern.compile("(?:能不能|可不可以|是否能|是否可以)(?:申请)?[退换]|(?:能|可以)(?:申请)?[退换](?:货|款|换货)?[吗么嘛？?]");

    private boolean isAfterSalesQuestion(String text) {
        if (RETURN_ELIGIBILITY.matcher(text).find()) return true;
        if (text.contains("到账") || text.contains("到帐")) return true;
        if (text.contains("退款") && REFUND_TIMING.stream().anyMatch(text::contains)) return true;
        boolean returns = text.contains("退货") || text.contains("换货") || text.contains("退换");
        return returns && (text.contains("运费") || text.contains("邮费"));
    }

    /**
     * 对一句用户输入做意图分类。
     */
    public Intent classify(String userInput) {
        String text = userInput == null ? "" : userInput.toLowerCase();

        // 转人工和售后咨询先于关键词打分，避免订单号、退货原因被当作提交授权。
        if (KEYWORDS.get(Intent.HUMAN).stream().anyMatch(text::contains)) return Intent.HUMAN;
        if (isAfterSalesQuestion(text)) return Intent.FAQ;

        // 强规则：明确在问"政策/规则/条款/条件"的是知识咨询，走 RAG 而不是业务流程
        // （"退货政策是什么" 是查知识，"我要退货" 才是办业务）
        for (String w : List.of("政策", "条款", "规则", "什么条件", "怎么规定", "如何规定的")) {
            if (text.contains(w)) return Intent.FAQ;
        }

        Intent best = Intent.UNKNOWN;
        int bestScore = 0;
        for (Map.Entry<Intent, List<String>> entry : KEYWORDS.entrySet()) {
            int score = 0;
            List<String> words = entry.getValue();
            for (int i = 0; i < words.size(); i++) {
                if (text.contains(words.get(i).toLowerCase())) {
                    score += (words.size() - i); // 越靠前的关键词权重越高
                }
            }
            if (score > bestScore) {
                bestScore = score;
                best = entry.getKey();
            }
        }

        // 携带订单号时，提高物流/退换货意图的可信度
        if (best == Intent.UNKNOWN && ORDER_NO_PATTERN.matcher(text).find()) {
            best = Intent.LOGISTICS;
        }
        return best;
    }

    /** 从文本中提取订单号（5~12 位数字，可带 ORD 前缀），未找到返回 null */
    public String extractOrderNo(String userInput) {
        if (userInput == null) return null;
        var m = ORDER_NO_PATTERN.matcher(userInput);
        return m.find() ? m.group(1) : null;
    }
}

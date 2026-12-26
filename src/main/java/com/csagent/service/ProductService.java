package com.csagent.service;

import com.csagent.data.MockDatabase;
import com.csagent.data.MockDatabase.Product;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 售前咨询工具：商品检索、价格、库存、促销信息查询。
 * 对应 Agent 的 Function Calling 工具 query_product。
 *
 * 检索策略（解决"所问非所答"问题）：
 * 1. 用户明确要"看看有什么/推荐"→ 返回全量商品列表；
 * 2. 否则从问句中清洗出商品词（剥离"查询/多少钱/的价格"等停用词），
 *    再对 商品名 / 货号 / 别名词典 做归一化模糊匹配；
 * 3. 匹配不到 → 如实回答"没有找到"，绝不罗列无关商品糊弄用户。
 */
public class ProductService {

    /** 明确表示"想看全部商品"的措辞（注意：不能收录"有什么"这类过泛的词，
     *  否则"苹果手机有什么优惠"会被误判为泛查询） */
    private static final List<String> GENERIC_WORDS = List.of(
            "推荐", "有什么商品", "有哪些商品", "所有商品", "全部商品",
            "都有什么商品", "卖什么", "有什么东西卖", "商品列表", "逛一逛", "逛逛");

    /** 问句中的功能词/停用词：清洗查询词时剥掉，只留下商品词 */
    private static final List<String> STOP_WORDS = List.of(
            "查询一下", "查一下", "查询", "请问", "我想", "我要", "我想买", "帮我", "麻烦",
            "的价格", "价格", "多少钱", "多少米", "什么价", "报价",
            "有优惠吗", "有优惠", "优惠", "促销", "打折", "优惠券",
            "有货吗", "有货", "现货", "库存",
            "怎么样", "好不好", "值得买吗", "参数", "规格", "保修",
            "介绍一下", "介绍", "了解一下", "了解",
            "哪个便宜", "哪个好", "哪款好", "哪个", "哪款", "哪一款", "对比", "比较", "区别", "和", "与",
            "一下", "呢", "啊", "呀", "吗", "嘛", "了", "的",
            "?", "？", "！", "!", ",", "，", "。", " ");

    /**
     * 售前检索主入口：直接接收用户原始问句，返回可拼入回复的查询结果。
     */
    public String searchByUserInput(String userInput) {
        String guide = ShoppingGuide.answer(userInput);
        if (guide != null) return guide;
        if (isGenericQuery(userInput)) {
            return formatProducts(MockDatabase.allProducts(), "本店在售商品");
        }

        String keyword = cleanKeyword(userInput);
        if (keyword.isEmpty()) {
            // 抽不出商品词，按泛查询处理，但提示用户可以指定商品
            return formatProducts(MockDatabase.allProducts(), "本店在售商品")
                    + "\n（如想了解某款商品，直接告诉我商品名即可）";
        }

        List<Product> hits = fuzzySearch(keyword);
        if (hits.isEmpty()) {
            return "抱歉，没有找到与「" + keyword + "」相关的商品。"
                    + "本店主营手机数码、电脑配件和生活家电，"
                    + "您可以换个说法再问我，或输入「转人工」由人工客服帮您查找。";
        }
        return formatProducts(hits, "为您找到 " + hits.size() + " 款相关商品");
    }

    /** 是否是"看看有什么商品"这类泛查询 */
    public boolean isGenericQuery(String userInput) {
        if (userInput == null) return false;
        for (String w : GENERIC_WORDS) {
            if (userInput.contains(w)) return true;
        }
        return false;
    }

    /**
     * 清洗用户问句，提取商品关键词。
     * 例："查询iPhone18的价格" → "iphone18"；"蓝牙耳机多少钱，有优惠吗" → "蓝牙耳机"
     */
    public String cleanKeyword(String userInput) {
        if (userInput == null) return "";
        String kw = userInput.trim();
        // 反复剥离，直到稳定（处理"查询一下iPhone18的价格"这类多层停用词）
        boolean changed = true;
        while (changed) {
            changed = false;
            for (String sw : STOP_WORDS) {
                if (kw.contains(sw)) {
                    kw = kw.replace(sw, "");
                    changed = true;
                }
            }
        }
        return kw.trim();
    }

    /**
     * 模糊检索：商品名 / 货号 / 别名词典 三路匹配（忽略大小写与空格）。
     */
    public List<Product> fuzzySearch(String keyword) {
        String nk = normalize(keyword);
        Set<Product> hits = new LinkedHashSet<>();

        for (Product p : MockDatabase.allProducts()) {
            String name = normalize(p.name);
            // 1. 商品名互相包含（"iphone18" 命中 "iPhone 18"；"机械键盘k87" 命中 "机械键盘 K87"）
            if (name.contains(nk) || nk.contains(name)) {
                hits.add(p);
                continue;
            }
            // 2. 货号匹配
            if (p.sku.equalsIgnoreCase(nk)) {
                hits.add(p);
                continue;
            }
            // 3. 别名词典：别名出现在查询词中，或查询词出现在别名中
            for (String alias : p.aliases) {
                String na = normalize(alias);
                if (na.isEmpty()) continue;
                if (nk.contains(na) || na.contains(nk)) {
                    hits.add(p);
                    break;
                }
            }
        }
        return new ArrayList<>(hits);
    }

    /** 归一化：小写 + 去空格，消除"iPhone 18"与"iphone18"的差异 */
    private String normalize(String s) {
        return s == null ? "" : s.toLowerCase().replaceAll("[\\s　]+", "");
    }

    private String formatProducts(List<Product> products, String title) {
        StringBuilder sb = new StringBuilder();
        if (title != null && !title.isEmpty()) {
            sb.append(title).append("：\n");
        }
        for (Product p : products) {
            sb.append("【").append(p.name).append("】（货号 ").append(p.sku).append("）\n")
              .append("  价格：¥").append(String.format("%.2f", p.price)).append("\n")
              .append("  库存：").append(p.stock > 0 ? p.stock + " 件，现货可发" : "暂时缺货，可预约到货提醒").append("\n")
              .append("  促销：").append(p.promotion).append("\n")
              .append("  说明：").append(p.description).append("\n");
        }
        return sb.toString().trim();
    }
}

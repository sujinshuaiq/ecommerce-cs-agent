package com.csagent.service;

import com.csagent.data.MockDatabase;
import com.csagent.data.MockDatabase.Product;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** 按店铺标价比较，不假定优惠券可叠加，也不把缺货商品列为推荐。 */
final class ShoppingGuide {
    private static final Pattern COMPARE = Pattern.compile("对比|比较|区别|哪个|哪款|哪一款|谁便宜|差价|vs");
    private static final Pattern ASK = Pattern.compile("推荐|预算|帮我选|怎么选|元以[内下]|不超过");
    private static final Pattern RANGE = Pattern.compile("(\\d{1,8})元?[-~到至](\\d{1,8})元?");
    private static final Pattern LIMIT = Pattern.compile("(?:预算|不超过|最多|上限|[¥￥])(?:是|为)?(\\d{1,8})|(\\d{1,8})元(?:以内|以下|内|左右|预算)");
    private static final List<String> PHONES = List.of("P2001", "P2002", "P2003");

    private ShoppingGuide() {}

    static String answer(String input) {
        if (input == null) return null;
        String text = normalize(input);
        if (!ASK.matcher(text).find() && !COMPARE.matcher(text).find()) return null;
        var all = MockDatabase.allProducts();
        var named = all.stream().filter(p -> matches(p, text)).toList();
        boolean compare = COMPARE.matcher(text).find();
        if (compare && named.size() >= 2 && !ASK.matcher(text).find()) return compare(named);
        if (compare && !ASK.matcher(text).find()) {
            return "请告诉我两款商品的名称或货号，例如「耳机和键盘哪个便宜」。";
        }

        var range = RANGE.matcher(text);
        var limit = LIMIT.matcher(text);
        int min = 0;
        int max = Integer.MAX_VALUE;
        if (range.find()) {
            min = Integer.parseInt(range.group(1));
            max = Integer.parseInt(range.group(2));
            if (min > max) return "预算下限高于上限，请重新输入价格范围。";
        } else if (limit.find()) {
            max = Integer.parseInt(limit.group(1) == null ? limit.group(2) : limit.group(1));
        }
        List<String> use = useCase(text);
        String residual = text.replaceAll("请|帮我|给我|推荐|一下|一款|预算|不超过|以内|以下|左右|商品|产品|好物|东西|有什么|[0-9¥￥~到至元的内？?，,。-]", "");
        if (named.isEmpty() && use.isEmpty() && !residual.isEmpty()) {
            return "暂时没有匹配的商品，请提供品类、使用场景或预算。";
        }
        int low = min;
        int high = max;
        var candidates = (named.isEmpty() ? all : named).stream()
                .filter(p -> !named.isEmpty() || use.isEmpty() || use.contains(p.sku))
                .filter(p -> p.stock > 0 && p.price >= low && p.price <= high)
                .sorted(Comparator.comparingInt((Product p) -> use.contains(p.sku) ? use.indexOf(p.sku) : use.size())
                        .thenComparingDouble(p -> p.price).thenComparing(p -> p.sku))
                .limit(3).toList();
        if (candidates.isEmpty()) return "当前没有符合条件的现货商品，可调整预算或品类。";
        var reply = new StringBuilder("现货推荐（按标价筛选，未扣除优惠）：");
        candidates.forEach(p -> append(reply, p));
        return reply.toString();
    }

    private static List<String> useCase(String text) {
        if (text.matches(".*(办公|学习|上课|写代码).*")) return List.of("P1002", "P1005", "P1007", "P2004");
        if (text.matches(".*(通勤|出差|旅行).*")) return List.of("P1001", "P1004", "P2004");
        if (text.matches(".*(游戏|电竞).*")) return List.of("P1007", "P1002", "P1001");
        if (text.matches(".*(听歌|音乐).*")) return List.of("P1001", "P1006");
        return List.of();
    }

    private static boolean matches(Product product, String text) {
        if (product.sku.equals("P2001") && text.contains("iphone18pro")) {
            text = text.replace("iphone18pro", "");
        }
        if (product.sku.equals("P2001") && text.contains("苹果平板")) text = text.replace("苹果平板", "");
        if (text.contains(normalize(product.sku)) || text.contains(normalize(product.name))) return true;
        if (PHONES.contains(product.sku) && text.contains("手机") && !text.matches(".*(苹果|华为|iphone|mate).*")) {
            return true;
        }
        return product.aliases.stream().map(ShoppingGuide::normalize).anyMatch(text::contains);
    }

    private static String normalize(String text) {
        return text.replaceAll("[\\s　]+", "").toLowerCase(Locale.ROOT);
    }

    private static String compare(List<Product> named) {
        var byPrice = named.stream().sorted(Comparator.comparingDouble(p -> p.price)).toList();
        Product first = byPrice.get(0);
        double delta = byPrice.get(byPrice.size() - 1).price - first.price;
        var reply = new StringBuilder("商品对比（按标价从低到高）：");
        byPrice.forEach(p -> append(reply, p));
        return reply.append(String.format(Locale.ROOT, "%n%s标价最低，最高与最低相差 ¥%.2f。", first.name, delta))
                .toString();
    }

    private static void append(StringBuilder reply, Product p) {
        reply.append(String.format(Locale.ROOT, "%n%s（%s）¥%.2f，%s。%s。%s",
                p.name, p.sku, p.price, p.stock > 0 ? "现货" : "缺货", p.description, p.promotion));
    }
}

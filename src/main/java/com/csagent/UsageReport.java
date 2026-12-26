package com.csagent;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 进程级累计，仅保存计数，不保留模型请求、回复及用户消息。 */
final class UsageReport {
    private static final Pattern USAGE = Pattern.compile("\"usage\"\\s*:\\s*\\{");
    private static final Pattern INPUT = field("prompt_tokens|input_tokens");
    private static final Pattern OUTPUT = field("completion_tokens|output_tokens");
    private static final Pattern TOTAL = field("total_tokens");
    private final BigDecimal inputRate;
    private final BigDecimal outputRate;
    private final BigDecimal embeddingRate;
    private long chatCalls, embeddingCalls, failed, missing, input, output, embedding;
    private long turns, elapsed, errors, handoffs, corrections;

    UsageReport(Map<String, String> settings) {
        inputRate = rate(settings.get("CS_INPUT_CNY_PER_MILLION"));
        outputRate = rate(settings.get("CS_OUTPUT_CNY_PER_MILLION"));
        embeddingRate = rate(settings.get("CS_EMBED_CNY_PER_MILLION"));
    }

    private static Pattern field(String name) {
        return Pattern.compile("\"(?:" + name + ")\"\\s*:\\s*([0-9]{1,12})\\s*[,}]");
    }

    private static BigDecimal rate(String value) {
        return value != null && value.matches("[0-9]{1,9}(\\.[0-9]{1,9})?") ? new BigDecimal(value) : null;
    }

    // 只保留 usage 的直接字段，避免把嵌套明细或后续对象误计为本次用量。
    private static String usageFields(String json) {
        Matcher usage = USAGE.matcher(json);
        if (!usage.find()) return "";
        var fields = new StringBuilder();
        int depth = 0;
        boolean quoted = false;
        for (int i = usage.end(); i < json.length() && i - usage.end() < 4096; i++) {
            char c = json.charAt(i);
            if (quoted && c == '\\') {
                i++;
                continue;
            }
            if (c == '"') quoted = !quoted;
            if (!quoted && (c == '{' || c == '[')) depth++;
            if (depth == 0) fields.append(c);
            if (!quoted && (c == '}' || c == ']') && --depth < 0) return c == '}' ? fields.toString() : "";
        }
        return "";
    }

    private static long read(Pattern pattern, String fields) {
        Matcher matcher = pattern.matcher(fields);
        return matcher.find() ? Long.parseLong(matcher.group(1)) : -1;
    }

    synchronized void record(boolean vector, int status, String json) {
        if (vector) embeddingCalls++; else chatCalls++;
        if (status != 200) failed++;
        String fields = usageFields(json);
        long prompt = read(INPUT, fields);
        if (vector && prompt < 0) prompt = read(TOTAL, fields);
        long completion = vector ? 0 : read(OUTPUT, fields);
        if (prompt < 0 || completion < 0) {
            missing++;
        } else if (vector) {
            embedding += prompt;
        } else {
            input += prompt;
            output += completion;
        }
    }

    synchronized void turn(long nanos, List<String> trace) {
        turns++;
        elapsed += nanos;
        if (trace.stream().anyMatch(s -> s.contains("EXCEPTION") || s.contains("异常") || s.contains("工单请求中断"))) errors++;
        if (trace.stream().anyMatch(s -> s.startsWith("[human]"))) handoffs++;
        if (trace.stream().anyMatch(s -> s.contains("无依据数据"))) corrections++;
    }

    private String cost() {
        if ((input > 0 && inputRate == null) || (output > 0 && outputRate == null)
                || (embedding > 0 && embeddingRate == null)) return "缺少适用单价";
        if (chatCalls + embeddingCalls == missing && missing > 0) return "缺少用量";
        BigDecimal total = amount(input, inputRate).add(amount(output, outputRate)).add(amount(embedding, embeddingRate));
        return "¥" + total.movePointLeft(6).setScale(8, RoundingMode.HALF_UP).toPlainString()
                + (missing > 0 ? "（仅已知用量）" : "");
    }

    private static BigDecimal amount(long tokens, BigDecimal price) {
        return tokens == 0 ? BigDecimal.ZERO : price.multiply(BigDecimal.valueOf(tokens));
    }

    synchronized String summary() {
        return "本进程对话 " + turns + " 轮，平均 " + elapsed / Math.max(1, turns) / 1_000_000
                + " ms，异常轮次 " + errors + "，人工相关轮次 " + handoffs + "，事实纠正 " + corrections
                + "\n模型请求（含建库及重试）：聊天 " + chatCalls + "，向量 " + embeddingCalls
                + "，失败 " + failed + "，缺少用量 " + missing
                + "\nToken：输入 " + input + "，输出 " + output + "，向量 " + embedding + "。累计费用估算：" + cost();
    }
}

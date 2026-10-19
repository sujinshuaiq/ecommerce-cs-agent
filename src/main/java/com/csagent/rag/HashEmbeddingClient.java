package com.csagent.rag;

import java.util.ArrayList;
import java.util.List;

/**
 * 离线哈希 Embedding（演示用）：
 * 中文按字 + 相邻字 bigram、英文/数字按词切分，哈希到固定维度并做 sublinear TF 加权 + L2 归一化。
 * 词面重叠度高的文本余弦相似度高，足够演示完整 RAG 链路；
 * 生产环境替换为真实 Embedding 模型（语义匹配能力来自模型本身，接口不变）。
 */
public class HashEmbeddingClient implements EmbeddingClient {

    private static final int DIM = 512;

    @Override
    public float[] embed(String text) {
        float[] v = new float[DIM];
        for (String token : tokenize(text)) {
            int idx = (token.hashCode() & 0x7fffffff) % DIM;
            v[idx] += 1f;
        }
        // sublinear TF：1 + log(tf)，抑制高频词支配
        double norm = 0;
        for (int i = 0; i < DIM; i++) {
            if (v[i] > 0) v[i] = (float) (1 + Math.log(v[i]));
            norm += v[i] * v[i];
        }
        norm = Math.sqrt(norm);
        if (norm > 0) {
            for (int i = 0; i < DIM; i++) v[i] /= (float) norm;
        }
        return v;
    }

    @Override
    public List<float[]> embedBatch(List<String> texts) {
        // CPU 密集型，用并行流加速批量入库
        return texts.parallelStream().map(this::embed).toList();
    }

    @Override
    public int dimension() {
        return DIM;
    }

    @Override
    public String name() {
        return "hash-embedding-512d（离线演示）";
    }

    @Override
    public double defaultRelevanceThreshold() {
        // 实测分布：无关问题约 0.06，相关知识约 0.2~0.35
        return 0.15;
    }

    /** 切词：CJK 单字 + bigram；连续的字母/数字作为一个词 */
    static List<String> tokenize(String text) {
        List<String> tokens = new ArrayList<>();
        if (text == null) return tokens;
        String s = text.toLowerCase();
        StringBuilder ascii = new StringBuilder();
        char prevCjk = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 128 && Character.isLetterOrDigit(c)) {
                ascii.append(c);
                prevCjk = 0;
            } else if (isCjk(c)) {
                flushAscii(ascii, tokens);
                tokens.add(String.valueOf(c));
                if (prevCjk != 0) tokens.add("" + prevCjk + c);
                prevCjk = c;
            } else {
                flushAscii(ascii, tokens);
                prevCjk = 0;
            }
        }
        flushAscii(ascii, tokens);
        return tokens;
    }

    private static void flushAscii(StringBuilder ascii, List<String> tokens) {
        if (ascii.length() > 0) {
            tokens.add(ascii.toString());
            ascii.setLength(0);
        }
    }

    private static boolean isCjk(char c) {
        return c >= 0x4e00 && c <= 0x9fff;
    }
}

package com.csagent.rag;

import java.util.ArrayList;
import java.util.List;

/**
 * 文本切块：长文档按固定窗口 + 重叠区切分，保证语义完整。
 * 生产环境更常用语义切分（按段落/句子边界），这里用滑动窗口演示。
 */
public class TextChunker {

    private final int chunkSize;
    private final int overlap;

    public TextChunker(int chunkSize, int overlap) {
        if (overlap >= chunkSize) throw new IllegalArgumentException("overlap 必须小于 chunkSize");
        this.chunkSize = chunkSize;
        this.overlap = overlap;
    }

    public List<String> chunk(String text) {
        List<String> chunks = new ArrayList<>();
        if (text == null || text.isEmpty()) return chunks;
        if (text.length() <= chunkSize) {
            chunks.add(text);
            return chunks;
        }
        int step = chunkSize - overlap;
        for (int start = 0; start < text.length(); start += step) {
            int end = Math.min(start + chunkSize, text.length());
            chunks.add(text.substring(start, end));
            if (end == text.length()) break;
        }
        return chunks;
    }
}

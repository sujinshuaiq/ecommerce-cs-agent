package com.csagent.rag;

/**
 * 文本清洗：入库前的标准化处理。
 * 生产环境还包括：HTML 实体解码、敏感词过滤、繁简转换、去重（SimHash）等。
 */
public class TextCleaner {

    public String clean(String raw) {
        if (raw == null) return "";
        return raw
                // 1. 去 HTML 标签（爬取/富文本来源的数据）
                .replaceAll("<[^>]+>", " ")
                // 2. 去控制字符
                .replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "")
                // 3. 全角空格、连续空白折叠为单空格
                .replaceAll("[\\s　]+", " ")
                .trim();
    }
}

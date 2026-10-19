package com.csagent.rag;

/**
 * 知识库文档：一份原始知识（FAQ / 政策 / 商品资料）。
 */
public class Document {
    private final String id;
    private final String title;
    private final String content;
    /** 来源类型：policy（政策）/ faq（常见问题）/ product（商品资料） */
    private final String source;

    public Document(String id, String title, String content, String source) {
        this.id = id;
        this.title = title;
        this.content = content;
        this.source = source;
    }

    public String getId() { return id; }
    public String getTitle() { return title; }
    public String getContent() { return content; }
    public String getSource() { return source; }
}

package com.csagent.rag;

import com.csagent.LocalModel;

import java.io.IOException;
import java.util.Arrays;

public class OpenAiEmbeddingClientTest {
    public void testErrorBodyHiddenAndCircuitOpened() throws IOException {
        try (var model = new LocalModel("/embeddings", "PRIVATE_BODY", 500)) {
            var client = new OpenAiEmbeddingClient("PRIVATE_KEY", model.url(), "test");
            for (String text : new String[]{"PRIVATE_FIRST", "PRIVATE_SECOND"}) {
                if (!Arrays.equals(client.embed(text), new HashEmbeddingClient().embed(text))) {
                    throw new AssertionError("离线向量不匹配");
                }
            }
            model.verify(1, "500");
        }
    }

    public void testInvalidNumberHidden() throws IOException {
        try (var model = new LocalModel("/embeddings", "{\"embedding\":[PRIVATE_VALUE]}", 200)) {
            var client = new OpenAiEmbeddingClient("PRIVATE_KEY", model.url(), "test");
            if (client.embed("PRIVATE_INPUT").length == 0) throw new AssertionError("未返回离线向量");
            model.verify(1, "NumberFormatException");
        }
    }
}

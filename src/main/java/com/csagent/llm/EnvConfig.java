package com.csagent.llm;

import java.util.Map;

/**
 * 环境变量读取工具：兼容用户把 shell 格式粘贴进 IDEA 环境变量框的常见错误。
 * 例如 IDEA 中误填 `export OPENAI_MODEL="qwen3.8-flash"` 时，
 * 变量名会变成 "export OPENAI_MODEL"、值带引号 —— 这里统一纠正。
 */
public final class EnvConfig {

    private EnvConfig() { }

    /**
     * 读取环境变量，依次尝试：
     * 1. 精确键名；
     * 2. 以目标键名结尾的键（兼容 "export XXX" 前缀）；
     * 并剥离值两端多余的引号、空白。
     */
    public static String get(String key) {
        String value = System.getenv(key);
        if (value == null) {
            for (Map.Entry<String, String> e : System.getenv().entrySet()) {
                String k = e.getKey().trim();
                if (k.equals(key) || k.endsWith(" " + key)) {
                    value = e.getValue();
                    break;
                }
            }
        }
        return strip(value);
    }

    private static String strip(String v) {
        if (v == null) return null;
        v = v.trim();
        if (v.length() >= 2 && ((v.startsWith("\"") && v.endsWith("\""))
                || (v.startsWith("'") && v.endsWith("'")))) {
            v = v.substring(1, v.length() - 1).trim();
        }
        return v.isEmpty() ? null : v;
    }
}

package org.vtrade.llm.util;

import org.vtrade.llm.model.ChatMessage;

import java.util.List;

/**
 * Token 估算工具（无 tokenizer 依赖的启发式估算）
 * <p>
 * 估算规则：
 * - CJK 字符（中日韩）：约 1.5 字符/token
 * - 非 CJK 字符（英文/数字/符号）：约 4 字符/token
 * - 每条消息额外 4 token（role、分隔符等结构开销）
 * <p>
 * 精度：与真实 tokenizer 误差约 ±15%，足够用于截断/压缩判断。
 */
public final class TokenEstimator {

    private TokenEstimator() {}

    /**
     * 估算单段文本的 token 数
     */
    public static int estimate(String text) {
        if (text == null || text.isEmpty()) return 0;

        int cjk = 0;
        int other = 0;

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (isCJK(c)) {
                cjk++;
            } else {
                other++;
            }
        }

        // CJK: ~1.5 字符/token, 非CJK: ~4 字符/token
        return (int) Math.ceil(cjk / 1.5 + other / 4.0);
    }

    /**
     * 估算一组消息的 token 数（含每条消息的结构开销）
     */
    public static int estimateMessages(List<ChatMessage> messages) {
        if (messages == null || messages.isEmpty()) return 0;

        int total = 0;
        for (ChatMessage msg : messages) {
            total += estimate(msg.getTextContent());
            // 每条消息额外 4 token（role 名称 + 分隔符 + 格式开销）
            total += 4;
        }
        return total;
    }

    /**
     * 判断字符是否为 CJK（中日韩）字符
     */
    private static boolean isCJK(char c) {
        Character.UnicodeBlock block = Character.UnicodeBlock.of(c);
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_B
                || block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION
                || block == Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS
                || block == Character.UnicodeBlock.HIRAGANA
                || block == Character.UnicodeBlock.KATAKANA
                || block == Character.UnicodeBlock.HANGUL_SYLLABLES;
    }
}

package com.localmind.ai.kb.chunk;

import org.springframework.stereotype.Component;

/**
 * 默认 token 估算器（AI-07）：中文 1 字 ≈ 1 token，英文 4 字符 ≈ 1 token。
 *
 * <p>规则细节：
 * <ul>
 *   <li>中日韩文字（Han/Hiragana/Katakana/Hangul，含扩展区）每个码点计 1 token；</li>
 *   <li>其余非空白字符（英文、数字、标点、emoji 等）以空白为界按片段累计，
 *       每 4 个 UTF-16 单元向上取整计 1 token，即每个单词至少 1 token，空白本身不计；
 *       这样短单词密集的文本不会被严重低估；</li>
 *   <li>因此 {@code "中文abc"} 为 2 + 1 = 3 token，{@code "hello world"} 为 2 + 2 = 4 token。</li>
 * </ul>
 *
 * <p>这是无模型依赖的保守估算：真实 BPE 分词结果会有偏差，但对 1200/300 的切块边界
 * 足够稳定；生产接入真实 tokenizer 时只需替换 {@link TokenCounter} 实现。
 */
@Component
public class EstimateTokenCounter implements TokenCounter {

    /** 英文等非 CJK 字符每多少个 UTF-16 单元折算 1 token。 */
    private static final int LATIN_UNITS_PER_TOKEN = 4;

    @Override
    public int count(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int tokens = 0;
        int latinUnits = 0;
        int index = 0;
        while (index < text.length()) {
            int codePoint = text.codePointAt(index);
            int width = Character.charCount(codePoint);
            index += width;
            if (Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)) {
                tokens += latinTokens(latinUnits);
                latinUnits = 0;
                continue;
            }
            if (isCjk(codePoint)) {
                tokens += latinTokens(latinUnits);
                latinUnits = 0;
                tokens++;
            } else {
                latinUnits += width;
            }
        }
        return tokens + latinTokens(latinUnits);
    }

    private static int latinTokens(int units) {
        return units == 0 ? 0 : (units + LATIN_UNITS_PER_TOKEN - 1) / LATIN_UNITS_PER_TOKEN;
    }

    private static boolean isCjk(int codePoint) {
        return switch (Character.UnicodeScript.of(codePoint)) {
            case HAN, HIRAGANA, KATAKANA, HANGUL -> true;
            default -> false;
        };
    }
}

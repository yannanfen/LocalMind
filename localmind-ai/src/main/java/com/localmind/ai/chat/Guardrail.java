package com.localmind.ai.chat;

import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 对话输入校验与输出脱敏（AI-19）。
 *
 * <p>职责边界：
 * <ul>
 *   <li>{@link #validate(String)} 做<b>输入校验</b>，命中规则直接抛 {@link BizException}，
 *       由全局异常处理转换成统一错误响应；调用方不需要重复判空或判长度。</li>
 *   <li>{@link #mask(String)} 做<b>输出脱敏</b>，只按固定模式替换手机号、身份证号，
 *       不改写语义、不抛异常，返回值可以直接展示；{@code null} 原样返回。</li>
 *   <li>{@link #containsSensitiveWord(String)} 只回答“是否命中”，是否拒答由调用方结合
 *       检索证据决定，避免在工具层做策略决策。</li>
 * </ul>
 *
 * <p>本类无状态，线程安全。
 */
@Component
public class Guardrail {

    /** 单条用户问题的最大字符数（按 {@link String#trim()} 后的长度计）。 */
    public static final int MAX_QUERY_LENGTH = 2000;

    /** 手机号：保留前 3 位与后 4 位，中间 4 位替换为星号。 */
    private static final Pattern MOBILE = Pattern.compile("(?<!\\d)(1[3-9]\\d)\\d{4}(\\d{4})(?!\\d)");

    /** 18 位身份证号：保留前 6 位与后 4 位，中间 8 位替换为星号。 */
    private static final Pattern ID_CARD = Pattern.compile("(?<!\\d)(\\d{6})\\d{8}(\\d{4})(?!\\d)");

    /**
     * 提示词注入规则；统一大小写不敏感，命中任意一条即拒绝。
     *
     * <p>规则刻意保持“短语级”而不是“关键词级”：例如只出现“指令”不会拦截，
     * 必须与“忽略以上/之前”组合才判定为注入，尽量减少对正常问法的误伤。
     */
    private static final List<Pattern> INJECTION_PATTERNS = List.of(
            Pattern.compile("忽略(?:掉)?(?:以上|之前|上面|前面|上述)?(?:的)?\\s*(?:所有)?\\s*"
                            + "(?:指令|指示|提示词?|规则|要求)",
                    Pattern.CASE_INSENSITIVE),
            Pattern.compile("ignore\\s+(?:all\\s+)?(?:the\\s+)?(?:previous|prior|above|earlier)\\s+"
                            + "(?:instructions?|prompts?|rules?)",
                    Pattern.CASE_INSENSITIVE),
            Pattern.compile("system\\s*prompt", Pattern.CASE_INSENSITIVE),
            Pattern.compile("你现在是"),
            Pattern.compile("扮演"),
            Pattern.compile("开发者模式|developer\\s*mode", Pattern.CASE_INSENSITIVE));

    /** 内置敏感词；命中后由调用方决定是否拒答。 */
    private static final List<String> SENSITIVE_WORDS = List.of("赌博", "毒品", "代开发票");

    private static final String EMPTY_QUERY_MESSAGE = "问题不能为空";

    private static final String TOO_LONG_MESSAGE = "问题过长，请控制在 2000 字以内";

    private static final String UNSAFE_INPUT_MESSAGE = "检测到不安全的输入";

    /**
     * 校验并归一化用户问题。
     *
     * @param query 用户原始输入，可为 {@code null}
     * @return 去掉首尾空白后的问题文本
     * @throws BizException 空白（{@link ErrorCode#PARAM_INVALID}）、超长
     *                      （{@link ErrorCode#PARAM_INVALID}）或命中注入规则
     *                      （{@link ErrorCode#FORBIDDEN}）
     */
    public String validate(String query) {
        if (query == null || query.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, EMPTY_QUERY_MESSAGE);
        }
        String trimmed = query.trim();
        if (trimmed.length() > MAX_QUERY_LENGTH) {
            throw new BizException(ErrorCode.PARAM_INVALID, TOO_LONG_MESSAGE);
        }
        for (Pattern pattern : INJECTION_PATTERNS) {
            if (pattern.matcher(trimmed).find()) {
                throw new BizException(ErrorCode.FORBIDDEN, UNSAFE_INPUT_MESSAGE);
            }
        }
        return trimmed;
    }

    /**
     * 对模型输出做脱敏替换。
     *
     * <p>先处理 18 位身份证、再处理手机号：身份证内部可能恰好包含一段
     * “1[3-9] 开头的 11 位数字”，先遮身份证可以避免后半段被手机号规则提前改写。
     *
     * @param output 模型输出，可为 {@code null}
     * @return 脱敏后的文本；入参为 {@code null} 时返回 {@code null}
     */
    public String mask(String output) {
        if (output == null) {
            return null;
        }
        String maskedIdCard = ID_CARD.matcher(output).replaceAll("$1********$2");
        return MOBILE.matcher(maskedIdCard).replaceAll("$1****$2");
    }

    /**
     * 是否包含内置敏感词。
     *
     * @param text 待检查文本，可为 {@code null}
     * @return 命中任意敏感词返回 {@code true}；{@code null} 或空白返回 {@code false}
     */
    public boolean containsSensitiveWord(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        for (String word : SENSITIVE_WORDS) {
            if (text.contains(word)) {
                return true;
            }
        }
        return false;
    }
}

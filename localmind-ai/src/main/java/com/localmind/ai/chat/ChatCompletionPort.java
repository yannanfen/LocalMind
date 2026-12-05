package com.localmind.ai.chat;

import java.util.Collections;
import java.util.List;
import reactor.core.publisher.Flux;

/**
 * 对话补全端口（AI-25 / AI-30）。
 *
 * <p>服务层只依赖本接口，不直接依赖 Spring AI 的 {@code ChatClient}：
 * 单元测试可以用 {@code Flux.just(...)} 或 {@code Flux.error(...)} 精确控制
 * 流式返回与异常，不需要启动 Spring 上下文，也不会发起真实网络请求。
 *
 * <p>实现方负责超时与异常归一化；调用方（{@link ChatService}）只处理
 * {@code BizException} 与兜底文案。
 *
 * <p><b>工具调用约束</b>：单轮对话内模型最多调用工具 5 次（Spring AI 默认上限），
 * 整轮时长受适配器 30 秒总超时约束——即使模型反复调用工具，也不会无限拖长请求。
 */
public interface ChatCompletionPort {

    /**
     * 以流式方式生成回答。
     *
     * @param systemPrompt 系统提示词，可为 {@code null}
     * @param userPrompt   用户提示词（含检索资料与历史），可为 {@code null}
     * @return 逐 token 的文本流；实现方负责把底层异常映射为业务异常
     */
    default Flux<String> stream(String systemPrompt, String userPrompt) {
        return stream(systemPrompt, userPrompt, Collections.emptyList());
    }

    /**
     * 以流式方式生成回答，并允许模型调用工具。
     *
     * @param systemPrompt 系统提示词，可为 {@code null}
     * @param userPrompt   用户提示词（含检索资料与历史），可为 {@code null}
     * @param tools        本次可用的工具对象；为空表示不启用工具调用
     * @return 逐 token 的文本流；实现方负责把底层异常映射为业务异常
     */
    Flux<String> stream(String systemPrompt, String userPrompt, List<Object> tools);
}

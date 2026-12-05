package com.localmind.ai.chat;

import reactor.core.publisher.Flux;

/**
 * 对话补全端口（AI-25）。
 *
 * <p>服务层只依赖本接口，不直接依赖 Spring AI 的 {@code ChatClient}：
 * 单元测试可以用 {@code Flux.just(...)} 或 {@code Flux.error(...)} 精确控制
 * 流式返回与异常，不需要启动 Spring 上下文，也不会发起真实网络请求。
 *
 * <p>实现方负责超时与异常归一化；调用方（{@link ChatService}）只处理
 * {@code BizException} 与兜底文案。
 */
public interface ChatCompletionPort {

    /**
     * 以流式方式生成回答。
     *
     * @param systemPrompt 系统提示词，可为 {@code null}
     * @param userPrompt   用户提示词（含检索资料与历史），可为 {@code null}
     * @return 逐 token 的文本流；实现方负责把底层异常映射为业务异常
     */
    Flux<String> stream(String systemPrompt, String userPrompt);
}

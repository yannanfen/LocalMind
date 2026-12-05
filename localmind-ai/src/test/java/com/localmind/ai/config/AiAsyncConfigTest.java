package com.localmind.ai.config;

import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AI-10：知识库异步线程池参数（不启 Spring，直接实例化配置类）。
 */
class AiAsyncConfigTest {

    @Test
    void kbTaskExecutorShouldUseDocumentedPoolSize() {
        ThreadPoolTaskExecutor executor = new AiAsyncConfig().kbTaskExecutor();

        assertThat(executor.getThreadNamePrefix()).isEqualTo("kb-pipeline-");
        assertThat(executor.getCorePoolSize()).isEqualTo(2);
        assertThat(executor.getMaxPoolSize()).isEqualTo(4);
        assertThat(executor.getQueueCapacity()).isEqualTo(200);
        // 队列满时由提交线程执行，宁可拖慢上传也不能丢任务
        assertThat(executor.getThreadPoolExecutor().getRejectedExecutionHandler())
                .isInstanceOf(ThreadPoolExecutor.CallerRunsPolicy.class);

        executor.shutdown();
    }
}

package com.localmind.ai.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * 知识库（AI）异步任务配置（AI-10）。
 *
 * <p>上传/重建接口只把「处理文档」这件耗时任务丢进线程池，接口本身立即返回。
 * 线程池按 M1 预期的小规模文档量定容：core 2 / max 4 / queue 200，队列满后由调用线程执行，
 * 保证任务不丢。{@link #KB_EXECUTOR} 是 {@code @Async} 的限定名，避免与 Spring Boot
 * 默认 {@code applicationTaskExecutor} 混淆。
 */
@Configuration
@EnableAsync
public class AiAsyncConfig {

    /** 知识库文档处理线程池的 Bean 名，同时也是 {@code @Async} 的限定符。 */
    public static final String KB_EXECUTOR = "kbTaskExecutor";

    /** 检索两路并行执行的线程池 Bean 名（AI-16）。 */
    public static final String RETRIEVAL_EXECUTOR = "retrievalExecutor";

    private static final int RETRIEVAL_THREADS = 8;

    private static final int CORE_POOL_SIZE = 2;

    private static final int MAX_POOL_SIZE = 4;

    private static final int QUEUE_CAPACITY = 200;

    private static final int KEEP_ALIVE_SECONDS = 60;

    private static final String THREAD_NAME_PREFIX = "kb-pipeline-";

    @Bean(name = KB_EXECUTOR)
    public ThreadPoolTaskExecutor kbTaskExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(CORE_POOL_SIZE);
        executor.setMaxPoolSize(MAX_POOL_SIZE);
        executor.setQueueCapacity(QUEUE_CAPACITY);
        executor.setKeepAliveSeconds(KEEP_ALIVE_SECONDS);
        executor.setThreadNamePrefix(THREAD_NAME_PREFIX);
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.initialize();
        return executor;
    }

    /**
     * 检索两路（BM25 / KNN）并行执行用的线程池。
     *
     * <p>检索是 IO 等待型任务，固定 8 个守护线程足够；关闭容器时调用 {@code shutdown()}，
     * 已在执行的任务由超时逻辑自行取消。
     */
    @Bean(name = RETRIEVAL_EXECUTOR, destroyMethod = "shutdown")
    public ExecutorService retrievalExecutor() {
        return Executors.newFixedThreadPool(RETRIEVAL_THREADS, runnable -> {
            Thread thread = new Thread(runnable, "ai-retrieval-");
            thread.setDaemon(true);
            return thread;
        });
    }
}

package com.localmind.bootstrap.config;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

/**
 * Kafka 消费侧容错：重试 3 次后把仍失败的消息投递到死信 topic。
 *
 * <p><b>重试节奏</b>：{@link FixedBackOff#FixedBackOff(long, long)} 的第一个参数是重试间隔
 * 1000ms，第二个参数是“额外重试次数”2，加上首次消费共 3 次；3 次都失败才进死信，
 * 避免短暂的 DB/Redis 抖动把消息直接判死。
 *
 * <p><b>死信目的地固定 {@code seckill-order-dlq} 的 0 号分区</b>：死信 topic 不在这里用
 * {@code NewTopic} 声明——本地/测试环境可能根本没有 broker，声明会让启动阻塞；因此 topic 由
 * broker 自动创建，分区数取决于 broker 的 {@code num.partitions}。沿用源分区号在分区数
 * 少于源 topic 时会因 {@code UNKNOWN_PARTITION} 发布失败（消息既进不了死信又不会被提交，
 * 会被反复重投），所以统一落到 0 号分区：只要 topic 存在，0 号分区一定存在。原始
 * topic/partition/offset 由 recoverer 写入消息头（{@code kafka_original-*}），排查时不影响溯源。
 *
 * <p>该 bean 会被 Spring Boot 自动配置的监听容器工厂采纳，{@code @KafkaListener} 无需再显式引用。
 */
@Configuration
public class KafkaConfig {

    /** 秒杀落单失败的死信 topic。 */
    public static final String SECKILL_ORDER_DLQ_TOPIC = "seckill-order-dlq";

    /** 死信统一写入的分区号，见类注释。 */
    private static final int DEAD_LETTER_PARTITION = 0;

    /** 两次重试之间的间隔（毫秒）。 */
    private static final long RETRY_INTERVAL_MILLIS = 1000L;

    /** 额外重试次数：2 次重试 + 1 次首次消费 = 共 3 次。 */
    private static final long RETRY_ATTEMPTS = 2L;

    @Bean
    public DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> kafkaTemplate) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
                kafkaTemplate,
                (ConsumerRecord<?, ?> record, Exception exception) ->
                        new TopicPartition(SECKILL_ORDER_DLQ_TOPIC, DEAD_LETTER_PARTITION));

        return new DefaultErrorHandler(recoverer, new FixedBackOff(RETRY_INTERVAL_MILLIS, RETRY_ATTEMPTS));
    }
}

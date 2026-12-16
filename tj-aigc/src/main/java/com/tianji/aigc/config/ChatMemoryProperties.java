package com.tianji.aigc.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * 会话记忆相关配置。
 *
 * <pre>
 * tj:
 *   ai:
 *     memory:
 *       store: redis   # redis | mysql | mongo
 *       max: 100       # 记忆窗口最多保留多少条消息
 *       ttl: 7d        # 记忆过期时间（Redis key 的 TTL）
 * </pre>
 *
 * 三个字段都给了默认值，所以配置中心里不写也能正常启动，默认走 Redis。
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "tj.ai.memory")
public class ChatMemoryProperties {

    /**
     * 记忆的存储方式，决定 SpringAIConfig 里创建哪一个 ChatMemoryRepository 实现。
     * <p>
     * 注意：这个值只在<b>应用启动时</b>读一次用来选 Bean，
     * 在 Nacos 里改了之后必须重启服务才生效（不能运行时热切换）。
     */
    private Store store = Store.REDIS;

    /**
     * 记忆窗口大小：最多把最近多少条消息带给模型。
     * 太大浪费 token，太小会"忘事"，100 是比较常用的值。
     */
    private int max = 100;

    /**
     * 记忆过期时间，目前只用于 Redis（key 的 TTL）。
     * 支持 {@code 7d}、{@code 24h}、{@code 30m} 这类写法，Spring Boot 会自动转成 Duration。
     */
    private Duration ttl = Duration.ofDays(7);

    /**
     * 支持的存储类型。
     * 配置文件里写 {@code redis} / {@code Redis} / {@code REDIS} 都能识别（Spring Boot 绑定枚举时忽略大小写）。
     */
    public enum Store {
        /** 基于 Redis，热数据，最省事（默认） */
        REDIS,
        /** 基于 MySQL，持久化，换设备/重启后记忆还在 */
        MYSQL,
        /** 基于 MongoDB，一个会话一个文档，整篇原子替换 */
        MONGO
    }
}

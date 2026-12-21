package com.tianji.aigc.config;

import com.tianji.aigc.memory.MongoChatMemoryRepository;
import com.tianji.aigc.memory.MysqlChatMemoryRepository;
import com.tianji.aigc.memory.RedisChatMemoryRepository;
import com.tianji.aigc.tools.CourseTools;
import com.tianji.aigc.tools.OrderTools;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.client.advisor.SimpleLoggerAdvisor;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

@Slf4j
@Configuration // 配置类
public class SpringAIConfig {

    /**
     * 配置 ChatClient
     */
    @Bean // 创建 ChatClient Bean
    public ChatClient chatClient(ChatClient.Builder chatClientBuilder,
                                 Advisor loggerAdvisor, // 日志记录器
                                 Advisor messageChatMemoryAdvisor, // 聊天记忆
                                 CourseTools courseTools, // 课程工具
                                 OrderTools orderTools // 预下单工具
    ) {
        return chatClientBuilder
                .defaultAdvisors(loggerAdvisor,messageChatMemoryAdvisor) //添加 Advisor 功能增强
                .defaultTools(courseTools, orderTools)
                .build();
    }

    /**
     * 日志记录器
     */
    @Bean
    public Advisor loggerAdvisor() {
        return new SimpleLoggerAdvisor();
    }

    /**
     * 会话记忆的存储实现：根据配置 {@code tj.ai.memory.store} 决定用哪一个。
     * <p>
     * 这里是整个"多存储方案"里唯一需要 if/else 的地方，
     * 上层（ChatMemory、Advisor、ChatService）都只依赖 {@link ChatMemoryRepository} 接口，完全不用改。
     * <p>
     * 三个依赖说明：
     * <ul>
     *   <li>{@link StringRedisTemplate}：Spring Boot 自动配置，Redis 版用；</li>
     *   <li>{@link JdbcTemplate} + {@link TransactionTemplate}：Spring Boot 自动配置，MySQL 版用；</li>
     *   <li>{@link MongoTemplate}：引入了 spring-boot-starter-data-mongodb 就会自动配置，Mongo 版用。</li>
     * </ul>
     * 这些 Bean 都是"懒连接"的：比如选了 redis，MongoTemplate 虽然被创建，
     * 但不会主动去连 MongoDB，所以不会因为 Mongo 没开而启动失败。
     */
    @Bean
    public ChatMemoryRepository chatMemoryRepository(ChatMemoryProperties properties,
                                                     StringRedisTemplate stringRedisTemplate,
                                                     JdbcTemplate jdbcTemplate,
                                                     TransactionTemplate transactionTemplate,
                                                     MongoTemplate mongoTemplate) {
        ChatMemoryProperties.Store store = properties.getStore();
        // 打一行日志，启动时就能确认到底用的是哪个存储，排查问题很有用
        log.info("AI 会话记忆存储方式：{}，窗口大小：{} 条，TTL：{}", store, properties.getMax(), properties.getTtl());

        return switch (store) {
            case REDIS -> new RedisChatMemoryRepository(
                    stringRedisTemplate,
                    RedisChatMemoryRepository.DEFAULT_PREFIX,
                    properties.getTtl());
            case MYSQL -> new MysqlChatMemoryRepository(jdbcTemplate, transactionTemplate);
            case MONGO -> new MongoChatMemoryRepository(mongoTemplate);
        };
    }

    /**
     * 聊天记忆
     */
    @Bean
    public ChatMemory chatMemory(ChatMemoryRepository chatMemoryRepository,
                                 ChatMemoryProperties properties) {
        // 基于 chatMemoryRepository 对象构建 chatMemory 对象
        return MessageWindowChatMemory.builder()
                .chatMemoryRepository(chatMemoryRepository)
                .maxMessages(properties.getMax())
                .build();
    }

    /**
     * 基于Redis的会话记忆，聊天记忆整合到message列表中实现多轮对话
     */
    @Bean
    public Advisor messageChatMemoryAdvisor(ChatMemory chatMemory) {
        return MessageChatMemoryAdvisor.builder(chatMemory).build();
    }
}

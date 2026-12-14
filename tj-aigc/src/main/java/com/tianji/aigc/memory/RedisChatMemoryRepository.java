package com.tianji.aigc.memory;

import cn.hutool.core.collection.CollStreamUtil;
import jakarta.annotation.Resource;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.Message;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.List;
import java.util.Set;

/**
 * 基于Redis实现的ChatMemoryRepository
 */
public class RedisChatMemoryRepository implements ChatMemoryRepository {

    // 默认redis中key的前缀
    public static final String DEFAULT_PREFIX = "CHAT:";

    @Resource
    private StringRedisTemplate stringRedisTemplate;
    private final String prefix;

    public RedisChatMemoryRepository() {
        this.prefix = DEFAULT_PREFIX;
    }
    public RedisChatMemoryRepository(String prefix) {
        this.prefix = prefix;
    }


    @Override
    public List<String> findConversationIds() {
        Set<String> keys = stringRedisTemplate.keys(DEFAULT_PREFIX + "*");
        if (keys.isEmpty()){
            return List.of();
        }
        return keys.stream().map(key -> key.replace(DEFAULT_PREFIX, "")).toList();
    }

    @Override
    public List<Message> findByConversationId(String conversationId) {
        String redisKey = getKey(conversationId);
        var listOps = stringRedisTemplate.boundListOps(redisKey);

        // 获取所有消息
        List<String> messages = listOps.range(0, -1);

        return CollStreamUtil.toList(messages, MessageUtil::toMessage);
    }

    @Override
    public void saveAll(String conversationId, List<Message> messages) {
        // messages 是要保存的消息列表, 全量的,不是增量的
        String redisKey = getKey(conversationId);
        var listOps = stringRedisTemplate.boundListOps(redisKey);

        // 将原有消息删除
        deleteByConversationId(conversationId);

        // 再保存
        messages.forEach(message -> listOps.rightPush(MessageUtil.toJson(message)));

    }

    @Override
    public void deleteByConversationId(String conversationId) {
        stringRedisTemplate.delete(getKey(conversationId));
    }


    private String getKey(String conversationId) {
        return DEFAULT_PREFIX + conversationId;
    }
}

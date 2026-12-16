package com.tianji.aigc.memory;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.Message;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 基于Redis实现的ChatMemoryRepository
 * <p>
 * 存储结构：key = {prefix}{conversationId}，type = list，每个元素是一条消息的 JSON
 */
public class RedisChatMemoryRepository implements ChatMemoryRepository {

    // 默认redis中key的前缀
    public static final String DEFAULT_PREFIX = "CHAT:";

    // 【修复1】默认过期时间：7天（每次 saveAll 都会续期，即"滑动过期"）
    public static final Duration DEFAULT_TTL = Duration.ofDays(7);

    /**
     * 【修复4】原子覆盖脚本：DEL + RPUSH + EXPIRE 放在一次 Lua 调用里执行
     * <p>
     * 原来的写法是 deleteByConversationId() 之后再 forEach(rightPush)，
     * 中间会有"key 已删除、新数据还没写完"的空窗期：
     * 这时如果别的线程/实例查历史，会读到空记忆；而且 N 条消息要 N 次网络往返。
     * <p>
     * 参数约定：
     * KEYS[1] = 会话 key
     * ARGV[1] = TTL 秒数
     * ARGV[2..] = 消息 JSON
     * <p>
     * 注意：Redis 里同一会话的写必须是"串行"的，Lua 脚本本身就是单线程原子执行，
     * 所以这里天然满足 saveAll 的"全量覆盖"语义。
     */
    private static final RedisScript<Long> SAVE_ALL_SCRIPT = new DefaultRedisScript<>("""
            redis.call('DEL', KEYS[1])
            if #ARGV > 1 then
                redis.call('RPUSH', KEYS[1], unpack(ARGV, 2))
                redis.call('EXPIRE', KEYS[1], ARGV[1])
            end
            return 1
            """, Long.class);

    // 【修复3】改成构造器注入：不再用 @Resource 字段注入（Bean 由 SpringAIConfig 手动 new，字段注入不会生效）
    private final StringRedisTemplate stringRedisTemplate;

    // 【修复3】prefix 真正参与拼 key，而不再是"死字段"
    private final String prefix;

    // 【修复1】TTL 由构造器传入，后续步骤3接配置时直接换这里
    private final Duration ttl;

    public RedisChatMemoryRepository(StringRedisTemplate stringRedisTemplate) {
        this(stringRedisTemplate, DEFAULT_PREFIX, DEFAULT_TTL);
    }

    public RedisChatMemoryRepository(StringRedisTemplate stringRedisTemplate, String prefix, Duration ttl) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.prefix = prefix;
        this.ttl = ttl;
    }

    @Override
    public List<String> findConversationIds() {
        // 【修复2】用 SCAN 代替 KEYS：
        // KEYS 是 O(N) 且会阻塞 Redis 单线程，key 一多整个实例都会卡住；
        // SCAN 是游标式增量遍历，每次只取一小批，不阻塞。
        ScanOptions options = ScanOptions.scanOptions()
                .match(prefix + "*")   // 只扫我们这个业务前缀的 key
                .count(200)            // 每次建议返回的条数（提示值，Redis 可能多返回）
                .build();

        List<String> conversationIds = new ArrayList<>();
        // Cursor 用完必须关闭，否则连接不会归还；用 try-with-resources 保证关闭
        try (Cursor<String> cursor = stringRedisTemplate.scan(options)) {
            cursor.forEachRemaining(key -> conversationIds.add(key.substring(prefix.length())));
        }
        return conversationIds;
    }

    @Override
    public List<Message> findByConversationId(String conversationId) {
        // 空会话id直接返回空，避免拼出 "CHAT:" 这种脏 key
        if (StrUtil.isBlank(conversationId)) {
            return List.of();
        }

        // range(0, -1) = 取全部，返回顺序就是 push 的顺序（对话顺序）
        List<String> messages = stringRedisTemplate.opsForList().range(getKey(conversationId), 0, -1);

        // 【修复3】反序列化统一交给 MessageUtil，这样以后 MySQL/Mongo 版能复用同一套转换
        if (CollUtil.isEmpty(messages)) {
            return List.of();
        }
        return messages.stream()
                .map(MessageUtil::toMessage)
                .toList();
    }

    @Override
    public void saveAll(String conversationId, List<Message> messages) {
        // messages 是要保存的消息列表, 全量的,不是增量的
        if (StrUtil.isBlank(conversationId)) {
            return;
        }

        // 【修复4】先序列化，再动 Redis：
        // 如果某条消息序列化失败，此时旧数据还在，不会出现"删了旧的、新的也没写进去"的数据丢失。
        List<String> jsons = CollUtil.isEmpty(messages)
                ? List.of()
                : messages.stream().map(MessageUtil::toJson).toList();

        // ARGV[1] = TTL 秒数，ARGV[2..] = 消息 JSON
        List<String> args = new ArrayList<>(jsons.size() + 1);
        args.add(String.valueOf(ttl.getSeconds()));
        args.addAll(jsons);

        // 【修复4】一次 Lua 调用完成"删旧 + 写新 + 续期"，要么全成功，要么全不生效
        stringRedisTemplate.execute(SAVE_ALL_SCRIPT, List.of(getKey(conversationId)), args.toArray());
    }

    @Override
    public void deleteByConversationId(String conversationId) {
        if (StrUtil.isBlank(conversationId)) {
            return;
        }
        stringRedisTemplate.delete(getKey(conversationId));
    }

    // 【修复3】key 规则只在这里维护，且使用可配置的 prefix
    private String getKey(String conversationId) {
        return prefix + conversationId;
    }
}

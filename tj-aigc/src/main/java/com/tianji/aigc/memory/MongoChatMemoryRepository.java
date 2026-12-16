package com.tianji.aigc.memory;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.Message;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 基于 MongoDB 的会话记忆存储。
 *
 * <h3>一、存储模型</h3>
 * 一个会话 = 一个文档，{@code _id} 就是 conversationId，结构见 {@link ChatMemoryDocument}：
 * <pre>
 * { "_id": "1001_abc...", "messages": [ "{消息JSON}", "{消息JSON}" ], "updatedAt": ISODate(...) }
 * </pre>
 *
 * <h3>二、和 Redis / MySQL 版的区别</h3>
 * <ul>
 *   <li>Redis：会话 → 一个 list，需要 DEL + RPUSH（用 Lua 保证原子）；</li>
 *   <li>MySQL：会话 → 多行，需要"事务里先删后插"；</li>
 *   <li>Mongo：会话 → 一个文档，{@code save()} 就是<b>整篇原子替换</b>，
 *       不用删、不会有中间状态，一次网络往返，最简单。</li>
 * </ul>
 *
 * <h3>三、序列化</h3>
 * {@code messages} 里存的是 {@link MessageUtil#toJson(Message)} 的 JSON 字符串，
 * 和 Redis、MySQL 版完全相同，读取用 {@link MessageUtil#toMessage(String)}。
 * <p>
 * 为什么不像 MySQL 那样拆成多列、也不直接存 {@code MyMessage} 对象？
 * 直接存对象会让 Spring Data Mongo 在启动时递归解析 {@code MyMessage} 的字段类型，
 * 走到 {@code Media} 里的 JDK 类 {@code Charset} 时直接抛 {@code InaccessibleObjectException}，
 * 详见 {@link ChatMemoryDocument} 的类注释。
 *
 * <h3>四、已知限制</h3>
 * 单个文档上限 16MB。记忆窗口只有 {@code maxMessages} 条（默认 100）纯文本，
 * 远远够用；但如果以后要存图片/超长内容，就要改成"一条消息一个文档"的模型。
 */
public class MongoChatMemoryRepository implements ChatMemoryRepository {

    /** 集合名，和 ChatMemoryDocument 上的 @Document(collection=...) 保持一致 */
    private static final String COLLECTION = "chat_memory";

    private final MongoTemplate mongoTemplate;

    public MongoChatMemoryRepository(MongoTemplate mongoTemplate) {
        this.mongoTemplate = mongoTemplate;
    }

    /**
     * 查询所有会话 id。
     * <p>
     * 因为 {@code _id} 就是 conversationId，所以直接对 _id 做 distinct 即可，
     * 不用额外加一个 conversationId 字段（加了还得再维护一个索引）。
     * <p>
     * 注意：数据量大时 distinct 是全集合扫描，只适合管理/清理场景，不要放在聊天主链路上。
     */
    @Override
    public List<String> findConversationIds() {
        return mongoTemplate
                .getCollection(COLLECTION)
                .distinct("_id", String.class)
                .into(new ArrayList<>());
    }

    /**
     * 查询某个会话的全部消息（数组顺序 = 对话顺序）。
     * <p>
     * 返回空 List 表示"这个会话还没有历史"，第一次聊天时就是这种情况，属于正常。
     */
    @Override
    public List<Message> findByConversationId(String conversationId) {
        // 防御空参数：否则会拿 "" 去查 _id，虽然查不到但没意义
        if (StrUtil.isBlank(conversationId)) {
            return List.of();
        }

        // 一次查询拿到整个窗口，比 Redis 的 LRANGE、MySQL 的多行查询都省事
        ChatMemoryDocument document = mongoTemplate.findById(conversationId, ChatMemoryDocument.class);
        if (document == null || CollUtil.isEmpty(document.getMessages())) {
            return List.of();
        }

        // 每条都是 JSON 字符串，反序列化交给 MessageUtil
        return document.getMessages().stream()
                .map(MessageUtil::toMessage)
                .toList();
    }

    /**
     * 保存某个会话的完整消息列表。
     * <p>
     * <b>注意：这是"全量覆盖"，不是"追加"。</b>
     * 传进来的是窗口裁剪后的完整快照，所以这里直接整篇替换，
     * 不能写成"读出来、add 新消息、再存回去"，那样会重复。
     */
    @Override
    public void saveAll(String conversationId, List<Message> messages) {
        if (StrUtil.isBlank(conversationId)) {
            return;
        }

        // 第 1 步：先在内存里完成 Message → JSON 的转换。
        // 为什么先转换？如果转换失败抛异常，数据库里的旧记忆还没被动过，不会丢数据。
        List<String> storedMessages = CollUtil.isEmpty(messages)
                ? List.of()
                : messages.stream().map(MessageUtil::toJson).toList();

        // 第 2 步：没有消息 = 没有记忆，直接删掉文档，避免库里堆一堆空文档
        if (storedMessages.isEmpty()) {
            deleteByConversationId(conversationId);
            return;
        }

        // 第 3 步：整篇替换。save() 对已存在的 _id 是 replaceOne 语义：
        // 一个文档一个操作，天然原子，不会出现 Redis 那种"删了还没写完"的中间状态
        ChatMemoryDocument document = new ChatMemoryDocument();
        document.setId(conversationId);
        document.setMessages(storedMessages);
        document.setUpdatedAt(Instant.now());   // TTL 索引依赖这个字段
        mongoTemplate.save(document, COLLECTION);
    }

    /**
     * 删除某个会话的全部记忆（用户删会话 / 归档时调用）。
     */
    @Override
    public void deleteByConversationId(String conversationId) {
        if (StrUtil.isBlank(conversationId)) {
            return;
        }
        mongoTemplate.remove(
                Query.query(Criteria.where("_id").is(conversationId)),
                ChatMemoryDocument.class,
                COLLECTION);
    }
}

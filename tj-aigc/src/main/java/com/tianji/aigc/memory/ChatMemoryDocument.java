package com.tianji.aigc.memory;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.util.List;

/**
 * MongoDB 里"一个会话一个文档"的存储结构。
 *
 * <pre>
 * collection: chat_memory
 * {
 *   "_id": "1001_a1b2c3...",          // 直接用 conversationId 当主键，读的时候可以 findById
 *   "messages": [                     // 最近 N 条消息（窗口），数组顺序 = 对话顺序
 *     "{...USER 消息的 JSON...}",
 *     "{...ASSISTANT 消息的 JSON...}"
 *   ],
 *   "updatedAt": ISODate("2026-12-16T09:00:00Z")
 * }
 * </pre>
 *
 * <h3>为什么 messages 存的是 JSON 字符串，而不是 List&lt;MyMessage&gt;？</h3>
 * <b>这是一个踩过的坑，别改回对象类型：</b>
 * Spring Data Mongo 启动时会扫描所有 {@code @Document} 类，
 * 并<b>递归解析每个字段的类型</b>，把它们都当成"文档结构"来处理。
 * 如果这里声明成 {@code List<MyMessage>}，它就会顺着
 * {@code MyMessage.media} → {@code Media.mimeType}（{@code org.springframework.util.MimeType}）
 * → 找到里面的 {@code java.nio.charset.Charset} 字段，
 * 然后反射去访问 JDK 类的构造器，直接抛：
 * <pre>
 * Unable to make protected java.nio.charset.Charset(java.lang.String,java.lang.String[])
 * accessible: module java.base does not "opens java.nio.charset" to unnamed module
 * </pre>
 * 整个应用启动失败。而且 {@code Media.data} 是 {@code Resource} 接口，
 * 本来也没法原样存取。
 * <p>
 * 所以统一存 JSON 字符串：Mongo 只看到 String，不会去解析业务类；
 * 格式还和 Redis、MySQL 版完全一样（都是 {@link MessageUtil#toJson(Message)} 的结果），
 * 三种存储共用一套序列化，读写出问题时排查方式也一致。
 */
@Data
@Document(collection = "chat_memory")
public class ChatMemoryDocument {

    /** 直接用 conversationId 当主键（Spring Data Mongo 会把它映射到 _id） */
    @Id
    private String id;

    /** 最近 N 条消息（窗口），每个元素是一条消息的 JSON 字符串，数组顺序 = 对话顺序 */
    private List<String> messages;

    /**
     * 最后更新时间。
     * <p>
     * 两个用途：
     * 1. 排查时知道这个会话最后一次聊天是什么时候；
     * 2. 作为 TTL 索引的字段：Mongo 会定期扫描，把 updatedAt 超过 7 天的文档自动删掉，
     * 相当于 Redis 版 key 的 TTL，保证三种存储的"记忆保留时长"一致。
     * <p>
     * ⚠️ 这个索引需要开启自动建索引才会生效：
     * {@code spring.data.mongodb.auto-index-creation: true}
     * 不开启也没关系，只是记忆不会自动过期（需要手工清理）。
     */
    @Indexed(expireAfter = "7d")
    private Instant updatedAt;
}

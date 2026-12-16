package com.tianji.aigc.memory;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.Message;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;

/**
 * 基于 MySQL 的会话记忆存储。
 *
 * <h3>一、存储模型（先看懂这个，再看代码）</h3>
 * 一条消息 = 一条记录，一个会话 = 多条记录：
 * <pre>
 * conversation_id | seq | message_type | content
 * ----------------|-----|--------------|-------------------------------
 * 1001_abc...     |  0  | USER         | {"messageType":"USER",...}
 * 1001_abc...     |  1  | ASSISTANT    | {"messageType":"ASSISTANT",...}
 * 1001_abc...     |  2  | USER         | {"messageType":"USER",...}
 * </pre>
 * 表结构见 {@code src/main/resources/db/chat_memory.sql}。
 *
 * <h3>二、和 Redis 版的关键区别</h3>
 * <ul>
 *   <li>Redis：一个会话一个 key，value 是 list，一次 LRANGE 全取出来；</li>
 *   <li>MySQL：一个会话多行数据，靠 {@code seq} 排序后再拼成 list。</li>
 * </ul>
 * 两者都能存"最近 N 条消息的窗口"，但 MySQL 是持久化存储，
 * 用户换设备 / 服务重启后记忆还在，Redis 则可能因为过期或重启丢失。
 *
 * <h3>三、序列化</h3>
 * {@code content} 列存的是 {@link MessageUtil#toJson(Message)} 的结果，
 * 和 Redis 版完全是同一份 JSON {@code MessageUtil.toMessage(String)}，读取时不用按列拼装。
 * {@code message_type} 是冗余列，只为了用 SQL 排查时一眼能看出类型，读取逻辑不依赖它。
 *
 * <h3>四、需要的依赖</h3>
 * 构造器需要 {@link JdbcTemplate} 和 {@link TransactionTemplate}，
 * 这两个 Bean 由 Spring Boot 自动配置提供（不用自己声明）。
 */
public class MysqlChatMemoryRepository implements ChatMemoryRepository {

    /** 查询所有会话 id：管理 / 清理用，注意它会扫全表，不要放在聊天主链路上 */
    private static final String SQL_FIND_CONVERSATION_IDS =
            "SELECT DISTINCT conversation_id FROM chat_memory";

    /**
     * 按会话查消息：ORDER BY seq 保证顺序
     * （不能用 create_time 排序：同一条 SQL 批量插入的多行时间戳是一样的，顺序会乱）
     */
    private static final String SQL_FIND_BY_CONVERSATION_ID =
            "SELECT content FROM chat_memory WHERE conversation_id = ? ORDER BY seq ASC";

    /** 按会话删除：全量覆盖前要先删旧数据；删除会话时也用它 */
    private static final String SQL_DELETE_BY_CONVERSATION_ID =
            "DELETE FROM chat_memory WHERE conversation_id = ?";

    /** 批量插入：见 saveAll 里的用法 */
    private static final String SQL_INSERT =
            "INSERT INTO chat_memory (conversation_id, seq, message_type, content) VALUES (?, ?, ?, ?)";

    private final JdbcTemplate jdbcTemplate;

    /**
     * 事务模板：saveAll 里的"先删后插"必须在一个事务里，
     * 否则删完、插入失败时会话记忆就彻底没了。
     * （这里不用 @Transactional，因为本类不是 Spring 自动扫描的 Bean，
     *  而是后面由配置类手动 new 出来的，注解不会生效）
     */
    private final TransactionTemplate transactionTemplate;

    public MysqlChatMemoryRepository(JdbcTemplate jdbcTemplate, TransactionTemplate transactionTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * 查询所有会话 id。
     * <p>
     * {@code SELECT DISTINCT conversation_id}，配合 (conversation_id, seq) 索引走路；
     * 数据量大时可以给它加一层"会话活跃表"，这里为了简单保持直查。
     */
    @Override
    public List<String> findConversationIds() {
        return jdbcTemplate.queryForList(SQL_FIND_CONVERSATION_IDS, String.class);
    }

    /**
     * 查询某个会话的全部消息（按 seq 升序 = 对话顺序）。
     * <p>
     * 返回空 List 表示"这个会话没有历史"，不是异常：
     * 第一次聊天时就是这个结果，属于正常情况。
     */
    @Override
    public List<Message> findByConversationId(String conversationId) {
        // 防御空参数：否则会拼出 conversation_id = '' 这种无意义查询
        if (StrUtil.isBlank(conversationId)) {
            return List.of();
        }

        // 只取 content 一列，因为整条消息的 JSON 都在里面
        List<String> jsons = jdbcTemplate.queryForList(SQL_FIND_BY_CONVERSATION_ID, String.class, conversationId);
        if (CollUtil.isEmpty(jsons)) {
            return List.of();
        }

        // 反序列化统一交给 MessageUtil，和 Redis 版共用同一套转换逻辑
        return jsons.stream()
                .map(MessageUtil::toMessage)
                .toList();
    }

    /**
     * 保存某个会话的完整消息列表。
     * <p>
     * <b>注意：这是"全量覆盖"，不是"追加"</b>。
     * Spring AI 传进来的 {@code messages} 是"窗口裁剪后的完整快照"
     * （比如 [user1, assistant1, user2, assistant2]），
     * 所以这里必须先删掉旧数据，再整批写入，否则数据会指数级重复。
     */
    @Override
    public void saveAll(String conversationId, List<Message> messages) {
        if (StrUtil.isBlank(conversationId)) {
            return;
        }

        // 第 1 步：先在内存里把消息全部转成 SQL 参数。
        // 为什么先转换？如果某条消息序列化抛异常，此时数据库还没动，旧记忆仍然完好。
        List<Object[]> rows = new ArrayList<>();
        if (CollUtil.isNotEmpty(messages)) {
            for (int i = 0; i < messages.size(); i++) {
                Message message = messages.get(i);
                rows.add(new Object[]{
                        conversationId,                     // conversation_id
                        i,                                  // seq：list 的下标就是会话内顺序
                        message.getMessageType().name(),    // message_type：USER / ASSISTANT / ...
                        MessageUtil.toJson(message)         // content：整条消息的 JSON
                });
            }
        }

        // 第 2 步：删旧 + 批量插新，放在同一个事务里。
        // delete 和 batchUpdate 要么都成功，要么都回滚，不会出现"删了但没插进去"的空记忆。
        transactionTemplate.executeWithoutResult(status -> {
            jdbcTemplate.update(SQL_DELETE_BY_CONVERSATION_ID, conversationId);

            if (!rows.isEmpty()) {
                // batchUpdate 而不是 for 循环 update：
                // 一次数据库往返就能插 N 条，100 条消息也就几十毫秒
                jdbcTemplate.batchUpdate(SQL_INSERT, rows);
            }
        });
    }

    /**
     * 删除某个会话的全部记忆。
     * <p>
     * 调用时机：用户删除会话（{@code chatMemory.clear(conversationId)}）或业务上归档会话。
     * 不删的话数据会一直留着，只能靠定时任务清理 create_time 过旧的记录。
     */
    @Override
    public void deleteByConversationId(String conversationId) {
        if (StrUtil.isBlank(conversationId)) {
            return;
        }
        jdbcTemplate.update(SQL_DELETE_BY_CONVERSATION_ID, conversationId);
    }
}

-- ============================================================
-- AI 会话记忆表（ChatMemoryRepository 的 MySQL 实现）
-- 一条记录 = 一条消息，一个会话 = 多条记录
-- 对应 Java 代码：com.tianji.aigc.memory.MysqlChatMemoryRepository
-- ============================================================
CREATE TABLE IF NOT EXISTS `chat_memory`
(
    `id`              BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键，无业务含义',
    `conversation_id` VARCHAR(64) NOT NULL COMMENT '会话id，格式 userId_sessionId（user_id + 32位UUID，约34字符，留够64）',
    `seq`             INT         NOT NULL COMMENT '会话内顺序，从0开始，读取时按它排序',
    `message_type`    VARCHAR(16) NOT NULL COMMENT '消息类型：USER/ASSISTANT/SYSTEM/TOOL，冗余列，方便排查',
    `content`         MEDIUMTEXT  NOT NULL COMMENT '整条消息的JSON（MessageUtil.toJson 的结果）',
    `create_time`     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '写入时间，用于定时清理',
    PRIMARY KEY (`id`),
    -- 查询一定是"某会话的消息按顺序取"，所以这个联合索引是主查询路径
    KEY `idx_conv_seq` (`conversation_id`, `seq`),
    KEY `idx_create_time` (`create_time`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_bin COMMENT ='AI会话记忆（窗口数据）';
-- 说明：COLLATE 和同库 chat_session 表保持一致（utf8mb4_bin），
--       conversation_id 是 userId_uuid，区分大小写更安全

-- ------------------------------------------------------------
-- 以下语句不自动执行，需要时手工跑
-- ------------------------------------------------------------

-- 1. 清理 30 天前的记忆（对应 Redis 版 key 的 TTL）
--    DELETE 量大时建议分批，避免长时间锁表、撑爆 undo log
-- DELETE FROM chat_memory WHERE create_time < NOW() - INTERVAL 30 DAY LIMIT 10000;

-- 2. 查看某个会话存了什么（排查用）
-- SELECT seq, message_type, LEFT(content, 100) AS preview, create_time
-- FROM chat_memory WHERE conversation_id = '1001_你的sessionId' ORDER BY seq;

-- 3. 统计每个会话的消息条数（排查"为什么记忆条数不对"）
-- SELECT conversation_id, COUNT(*) AS cnt FROM chat_memory GROUP BY conversation_id;

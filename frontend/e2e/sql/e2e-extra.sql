-- E2E 专用 schema 补充：基线 SQL 之外的最新结构 + 隔离夹具
-- 由 frontend/e2e/support/e2e-db.mjs 在已 USE E2E 库后执行；不触碰开发库。

-- ===== Phase 4 / Round 5：多轮会话（Memory + 会话体系）=====
CREATE TABLE agent_conversation (
  id          BIGINT       NOT NULL AUTO_INCREMENT,
  student_id  INT          NOT NULL COMMENT '归属学生（来自登录态，绝不来自请求体）',
  title       VARCHAR(100) NULL     COMMENT '会话标题（首条消息前 20 字）',
  created_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  last_msg_at TIMESTAMP    NULL,
  PRIMARY KEY (id),
  KEY idx_agent_conv_student (student_id, last_msg_at)
) COMMENT 'Agent 会话（学生域，归属强校验）';

CREATE TABLE agent_message (
  id              BIGINT   NOT NULL AUTO_INCREMENT,
  conversation_id BIGINT   NOT NULL,
  role            VARCHAR(10) NOT NULL COMMENT 'user / assistant',
  content         TEXT     NOT NULL,
  created_at      TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_agent_msg_conv (conversation_id, id),
  CONSTRAINT fk_agent_msg_conv FOREIGN KEY (conversation_id)
    REFERENCES agent_conversation (id)
) COMMENT 'Agent 会话消息（user/assistant，不含 Tool 中间消息）';

-- ===== Phase 4 / Round 4：一师一槽一有效预约 唯一约束 =====
ALTER TABLE counseling_appointment
  ADD COLUMN active_slot_guard TINYINT
      GENERATED ALWAYS AS (CASE WHEN status = 3 THEN NULL ELSE 1 END) STORED,
  ADD UNIQUE KEY uk_counselor_slot
      (counselor_id, appointment_date, time_slot, active_slot_guard);

-- ===== 登录账号密码 =====
-- 当前登录只接受 BCrypt（F-4-3 起无明文兜底）；基线 SQL 为历史明文，
-- 这里统一替换为明文 "123456" 的 BCrypt 哈希（$2a$, cost 10），仅存在于 E2E 临时库。
UPDATE student
   SET password = '$2a$10$fQfsXAjkoHab8AhTa8CMKepulzOV5Ye4W4sGuVRIxotBF3oddIk0e';

-- ===== E2E 只读试卷夹具 =====
-- 基线两张试卷均为 is_deleted=1（非管理视角不可见）；插入一张启用试卷用于验证试卷浏览页。
-- 不显式指定主键：由数据库自增分配，避免高位主键污染 AUTO_INCREMENT。
INSERT INTO assessment_paper (name, duration_minutes, total_score, status, is_deleted, created_at)
VALUES ('E2E 测评试卷', 30, 100, 1, 0, NOW());

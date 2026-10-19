-- 扩展当前用户的独立账号池，保留已有加密会话。
ALTER TABLE source_connection
  MODIFY COLUMN status VARCHAR(24) NOT NULL,
  ADD COLUMN account_label VARCHAR(64) NOT NULL DEFAULT '抖音账号',
  ADD COLUMN enabled TINYINT(1) NOT NULL DEFAULT 1,
  ADD COLUMN account_key_hash CHAR(64) NULL,
  ADD COLUMN last_used_at DATETIME(3) NULL,
  ADD COLUMN last_error VARCHAR(300) NULL,
  ADD COLUMN verification_url_cipher TEXT NULL,
  ADD UNIQUE KEY uk_source_account_identity (user_id, platform, account_key_hash);

ALTER TABLE comment_fetch_state ADD COLUMN source_account_id BIGINT NULL;

CREATE TABLE source_account_policy (
  user_id BIGINT NOT NULL,
  strategy VARCHAR(16) NOT NULL DEFAULT 'ROUND_ROBIN',
  preferred_account_id BIGINT NULL,
  paused_until DATETIME(3) NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (user_id),
  CONSTRAINT fk_source_policy_user FOREIGN KEY (user_id) REFERENCES user_account (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

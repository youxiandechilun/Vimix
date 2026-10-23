-- TRANSCRIPTION 是独立模型类别，超过原三类模型的 8 字符长度。
ALTER TABLE model_config MODIFY COLUMN kind VARCHAR(24) NOT NULL;
ALTER TABLE user_model_preference MODIFY COLUMN kind VARCHAR(24) NOT NULL;

-- 音频转写独立授权和可恢复结果。模型配置可物理删除，不将结果表关联到可变配置。
-- UNKNOWN 在供应商外发前提交；进程中断后不得再次发送同一音频，需先核实或由管理员免除待核费用。
CREATE TABLE transcription_request (
  user_id BIGINT NOT NULL,
  cache_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  object_id BIGINT NOT NULL,
  request_id VARCHAR(40) NULL,
  authorization_id BIGINT NULL,
  status VARCHAR(16) NOT NULL,
  result_json JSON NULL,
  note VARCHAR(300) NULL,
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (user_id, cache_key),
  KEY idx_transcription_object (user_id, object_id, updated_at),
  KEY idx_transcription_authorization (authorization_id),
  CONSTRAINT fk_transcription_user FOREIGN KEY (user_id) REFERENCES user_account (id),
  CONSTRAINT fk_transcription_authorization FOREIGN KEY (authorization_id) REFERENCES billing_authorization (id),
  CONSTRAINT chk_transcription_status CHECK (status IN ('READY','UNKNOWN','COMPLETED','FAILED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

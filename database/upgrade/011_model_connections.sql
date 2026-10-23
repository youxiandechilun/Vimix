-- 同一服务连接共享 URL 与凭据，每个模型独立配置模型 ID、协议和能力。
CREATE TABLE model_connection (
  id BIGINT NOT NULL AUTO_INCREMENT,
  display_name VARCHAR(64) NOT NULL,
  base_url VARCHAR(500) NOT NULL,
  api_key_env VARCHAR(128) NULL,
  secret_ciphertext TEXT NULL,
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

ALTER TABLE model_config
  ADD COLUMN connection_id BIGINT NULL AFTER provider,
  ADD INDEX idx_model_connection (connection_id),
  ADD CONSTRAINT fk_model_connection FOREIGN KEY (connection_id) REFERENCES model_connection (id);

-- 保留旧环境变量接入；后续在后台填写 API Key 时替换为加密保存的凭据。
INSERT INTO model_connection (display_name, base_url, api_key_env, created_at, updated_at)
SELECT provider, base_url, api_key_env, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)
FROM model_config WHERE is_dev = 0 AND base_url IS NOT NULL
GROUP BY provider, base_url, api_key_env;

UPDATE model_config m JOIN model_connection c
  ON m.provider = c.display_name AND m.base_url = c.base_url AND m.api_key_env <=> c.api_key_env
SET m.connection_id = c.id WHERE m.is_dev = 0;

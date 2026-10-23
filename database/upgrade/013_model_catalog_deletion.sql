-- 可编辑模型配置可以物理删除；账务只保留最小历史身份和已固定的价格版本。
-- 此表不是模型目录：不保存 URL、凭据、启停、默认、能力或可恢复运行配置。
CREATE TABLE model_billing_identity (
  model_config_id BIGINT NOT NULL,
  code VARCHAR(64) NOT NULL,
  display_name VARCHAR(64) NOT NULL,
  kind VARCHAR(24) NOT NULL,
  protocol VARCHAR(40) NOT NULL,
  model_id VARCHAR(200) NOT NULL,
  captured_at DATETIME(3) NOT NULL,
  PRIMARY KEY (model_config_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 价格属于历史计费依据，不再随可编辑目录配置的生命周期删除。
-- 新授权仍在事务中锁定 model_config 与价格，模型删除与新授权保持串行。
ALTER TABLE model_price_version DROP FOREIGN KEY fk_price_model;

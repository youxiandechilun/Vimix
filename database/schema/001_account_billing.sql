-- Vimix 完整结构（MySQL 8.0，utf8mb4）。所有 DATETIME(3) 列保存 UTC 时刻。
-- 金额：法币用最小货币单位 BIGINT；积分用整数 microPoint（1 积分 = 10^6）；文本费率 DECIMAL(38,12)（积分／百万 token）。

SET NAMES utf8mb4;

-- ========== 账号与登录 ==========
CREATE TABLE user_account (
  id BIGINT NOT NULL AUTO_INCREMENT,
  account_name VARCHAR(64) NULL,
  password_hash VARCHAR(200) NULL,
  nickname VARCHAR(64) NOT NULL,
  avatar_object_id BIGINT NULL,
  email VARCHAR(190) NULL,
  email_verified_at DATETIME(3) NULL,
  phone VARCHAR(32) NULL,
  phone_verified_at DATETIME(3) NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
  is_dev TINYINT(1) NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_user_account_name (account_name),
  UNIQUE KEY uk_user_email (email),
  UNIQUE KEY uk_user_phone (phone)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE user_session (
  token_hash CHAR(64) NOT NULL,
  user_id BIGINT NOT NULL,
  created_at DATETIME(3) NOT NULL,
  expires_at DATETIME(3) NOT NULL,
  last_seen_at DATETIME(3) NOT NULL,
  PRIMARY KEY (token_hash),
  KEY idx_user_session_user (user_id),
  CONSTRAINT fk_user_session_user FOREIGN KEY (user_id) REFERENCES user_account (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE user_setting (
  user_id BIGINT NOT NULL,
  display_timezone VARCHAR(64) NULL,
  download_dir VARCHAR(500) NULL,
  notify_in_app TINYINT(1) NOT NULL DEFAULT 1,
  notify_email TINYINT(1) NOT NULL DEFAULT 0,
  notify_sms TINYINT(1) NOT NULL DEFAULT 0,
  cache_limit_mb INT NOT NULL DEFAULT 2048,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (user_id),
  CONSTRAINT fk_user_setting_user FOREIGN KEY (user_id) REFERENCES user_account (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 三种注册方式开关：PASSWORD / EMAIL / PHONE
CREATE TABLE registration_method (
  method VARCHAR(16) NOT NULL,
  enabled TINYINT(1) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  updated_by BIGINT NULL,
  PRIMARY KEY (method)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 邮件／短信通道：provider NONE / DEV_MAILBOX / 实际供应商代码
CREATE TABLE message_channel (
  channel VARCHAR(16) NOT NULL,
  provider VARCHAR(32) NOT NULL,
  status VARCHAR(16) NOT NULL,
  sender VARCHAR(190) NULL,
  secret_env VARCHAR(100) NULL,
  last_test_at DATETIME(3) NULL,
  last_test_result VARCHAR(200) NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (channel)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE verification_policy (
  id TINYINT NOT NULL,
  code_length TINYINT NOT NULL,
  ttl_seconds INT NOT NULL,
  resend_seconds INT NOT NULL,
  max_attempts TINYINT NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- purpose: REGISTER / LOGIN / BIND / RECOVER
CREATE TABLE verification_code (
  id BIGINT NOT NULL AUTO_INCREMENT,
  channel VARCHAR(16) NOT NULL,
  target VARCHAR(190) NOT NULL,
  purpose VARCHAR(16) NOT NULL,
  user_id BIGINT NULL,
  code_hash CHAR(64) NOT NULL,
  attempts TINYINT NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL,
  expires_at DATETIME(3) NOT NULL,
  consumed_at DATETIME(3) NULL,
  invalidated_at DATETIME(3) NULL,
  PRIMARY KEY (id),
  KEY idx_verification_target (channel, target, purpose, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 本机开发信箱：仅 local 环境的 DEV_MAILBOX 通道写入
CREATE TABLE dev_mailbox_message (
  id BIGINT NOT NULL AUTO_INCREMENT,
  channel VARCHAR(16) NOT NULL,
  target VARCHAR(190) NOT NULL,
  content VARCHAR(500) NOT NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  KEY idx_dev_mailbox_target (target, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ========== 管理员与审计 ==========
CREATE TABLE admin_user (
  id BIGINT NOT NULL AUTO_INCREMENT,
  username VARCHAR(64) NOT NULL,
  password_hash VARCHAR(200) NOT NULL,
  display_name VARCHAR(64) NOT NULL,
  permissions VARCHAR(500) NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_admin_username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE admin_session (
  token_hash CHAR(64) NOT NULL,
  admin_id BIGINT NOT NULL,
  created_at DATETIME(3) NOT NULL,
  expires_at DATETIME(3) NOT NULL,
  PRIMARY KEY (token_hash),
  CONSTRAINT fk_admin_session_admin FOREIGN KEY (admin_id) REFERENCES admin_user (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE audit_log (
  id BIGINT NOT NULL AUTO_INCREMENT,
  admin_id BIGINT NULL,
  action VARCHAR(64) NOT NULL,
  target_type VARCHAR(32) NOT NULL,
  target_id VARCHAR(64) NOT NULL,
  reason VARCHAR(500) NULL,
  detail VARCHAR(1000) NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  KEY idx_audit_target (target_type, target_id),
  KEY idx_audit_created (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ========== 会员 ==========
CREATE TABLE membership_plan (
  id BIGINT NOT NULL AUTO_INCREMENT,
  code VARCHAR(32) NOT NULL,
  name VARCHAR(64) NOT NULL,
  level_rank INT NOT NULL,
  is_base TINYINT(1) NOT NULL DEFAULT 0,
  badge_color VARCHAR(16) NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_membership_plan_code (code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE membership_plan_version (
  id BIGINT NOT NULL AUTO_INCREMENT,
  plan_id BIGINT NOT NULL,
  version_no INT NOT NULL,
  price_minor BIGINT NOT NULL,
  currency CHAR(3) NOT NULL,
  period_days INT NOT NULL,
  creator_limit INT NOT NULL,
  asset_image_limit INT NOT NULL,
  asset_video_limit INT NOT NULL,
  asset_audio_limit INT NOT NULL,
  asset_text_limit INT NOT NULL,
  max_image_bytes BIGINT NOT NULL,
  max_video_bytes BIGINT NOT NULL,
  max_audio_bytes BIGINT NOT NULL,
  max_video_seconds INT NOT NULL,
  max_audio_seconds INT NOT NULL,
  storage_bytes BIGINT NOT NULL,
  work_retention_days INT NULL,
  work_permanent TINYINT(1) NOT NULL DEFAULT 0,
  recovery_days INT NOT NULL,
  cycle_grant_micro BIGINT NOT NULL,
  purchasable TINYINT(1) NOT NULL DEFAULT 1,
  enabled TINYINT(1) NOT NULL DEFAULT 1,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_plan_version (plan_id, version_no),
  CONSTRAINT fk_plan_version_plan FOREIGN KEY (plan_id) REFERENCES membership_plan (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 一次购买形成一条权益；区间 [starts_at, ends_at)
CREATE TABLE membership_entitlement (
  id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  plan_version_id BIGINT NOT NULL,
  order_id BIGINT NULL,
  starts_at DATETIME(3) NOT NULL,
  ends_at DATETIME(3) NOT NULL,
  status VARCHAR(16) NOT NULL,
  upgraded_from_id BIGINT NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_entitlement_order (order_id),
  KEY idx_entitlement_user (user_id, starts_at),
  CONSTRAINT fk_entitlement_user FOREIGN KEY (user_id) REFERENCES user_account (id),
  CONSTRAINT fk_entitlement_version FOREIGN KEY (plan_version_id) REFERENCES membership_plan_version (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE membership_cycle (
  id BIGINT NOT NULL AUTO_INCREMENT,
  entitlement_id BIGINT NOT NULL,
  cycle_no INT NOT NULL,
  starts_at DATETIME(3) NOT NULL,
  ends_at DATETIME(3) NOT NULL,
  target_grant_micro BIGINT NOT NULL,
  granted_total_micro BIGINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_cycle (entitlement_id, cycle_no),
  CONSTRAINT fk_cycle_entitlement FOREIGN KEY (entitlement_id) REFERENCES membership_entitlement (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ========== 积分账本 ==========
CREATE TABLE credit_account (
  user_id BIGINT NOT NULL,
  balance_micro BIGINT NOT NULL DEFAULT 0,
  reserved_micro BIGINT NOT NULL DEFAULT 0,
  refund_frozen_micro BIGINT NOT NULL DEFAULT 0,
  version BIGINT NOT NULL DEFAULT 0,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (user_id),
  CONSTRAINT fk_credit_account_user FOREIGN KEY (user_id) REFERENCES user_account (id),
  CONSTRAINT ck_credit_account_nonneg CHECK (balance_micro >= 0 AND reserved_micro >= 0 AND refund_frozen_micro >= 0
    AND reserved_micro + refund_frozen_micro <= balance_micro)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- source_type: GRANT / PURCHASE / ADJUSTMENT
CREATE TABLE credit_batch (
  id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  source_type VARCHAR(16) NOT NULL,
  source_ref VARCHAR(100) NOT NULL,
  total_micro BIGINT NOT NULL,
  used_micro BIGINT NOT NULL DEFAULT 0,
  reserved_micro BIGINT NOT NULL DEFAULT 0,
  refund_frozen_micro BIGINT NOT NULL DEFAULT 0,
  credited_at DATETIME(3) NOT NULL,
  expires_at DATETIME(3) NULL,
  is_dev TINYINT(1) NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_credit_batch_source (source_type, source_ref),
  KEY idx_credit_batch_user (user_id, credited_at, id),
  CONSTRAINT fk_credit_batch_user FOREIGN KEY (user_id) REFERENCES user_account (id),
  CONSTRAINT ck_credit_batch_bounds CHECK (used_micro >= 0 AND reserved_micro >= 0 AND refund_frozen_micro >= 0
    AND used_micro + reserved_micro + refund_frozen_micro <= total_micro)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- entry_type: CREDIT / RESERVE / SETTLE / RELEASE / REVERSAL / ADJUST / REFUND_FREEZE / REFUND_DONE / REFUND_UNFREEZE
CREATE TABLE credit_ledger (
  id BIGINT NOT NULL AUTO_INCREMENT,
  event_key VARCHAR(120) NOT NULL,
  user_id BIGINT NOT NULL,
  batch_id BIGINT NULL,
  entry_type VARCHAR(20) NOT NULL,
  amount_micro BIGINT NOT NULL,
  balance_after_micro BIGINT NOT NULL,
  available_after_micro BIGINT NOT NULL,
  authorization_id BIGINT NULL,
  order_id BIGINT NULL,
  ref_event_id BIGINT NULL,
  operator VARCHAR(64) NOT NULL,
  note VARCHAR(300) NULL,
  is_dev TINYINT(1) NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_credit_ledger_event (event_key),
  KEY idx_credit_ledger_user (user_id, created_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ========== 模型、价格与偏好 ==========
-- kind: TEXT / IMAGE / VIDEO；protocol 文本为 SDK adapter 名，媒体为适配器代码
CREATE TABLE model_config (
  id BIGINT NOT NULL AUTO_INCREMENT,
  code VARCHAR(64) NOT NULL,
  display_name VARCHAR(64) NOT NULL,
  kind VARCHAR(8) NOT NULL,
  protocol VARCHAR(40) NOT NULL,
  provider VARCHAR(40) NOT NULL,
  base_url VARCHAR(300) NULL,
  api_key_env VARCHAR(100) NULL,
  model_id VARCHAR(120) NOT NULL,
  accepts_images TINYINT(1) NOT NULL DEFAULT 0,
  reasoning_efforts VARCHAR(100) NULL,
  context_window INT NULL,
  max_output_tokens INT NULL,
  input_types VARCHAR(100) NULL,
  max_duration_seconds INT NULL,
  supports_cancel TINYINT(1) NOT NULL DEFAULT 0,
  usage_mapping_version VARCHAR(40) NULL,
  enabled TINYINT(1) NOT NULL DEFAULT 0,
  is_default TINYINT(1) NOT NULL DEFAULT 0,
  is_dev TINYINT(1) NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_model_code (code),
  KEY idx_model_kind (kind, enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE model_price_version (
  id BIGINT NOT NULL AUTO_INCREMENT,
  model_config_id BIGINT NOT NULL,
  version_no INT NOT NULL,
  rate_uncached_input DECIMAL(38,12) NULL,
  rate_output DECIMAL(38,12) NULL,
  rate_cache_read DECIMAL(38,12) NULL,
  rate_cache_write DECIMAL(38,12) NULL,
  unit_price_micro BIGINT NULL,
  cost_evidence VARCHAR(500) NULL,
  effective_at DATETIME(3) NOT NULL,
  enabled TINYINT(1) NOT NULL DEFAULT 1,
  created_by BIGINT NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_price_version (model_config_id, version_no),
  CONSTRAINT fk_price_model FOREIGN KEY (model_config_id) REFERENCES model_config (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- model_config_id 为空表示“使用管理员默认”
CREATE TABLE user_model_preference (
  user_id BIGINT NOT NULL,
  kind VARCHAR(8) NOT NULL,
  model_config_id BIGINT NULL,
  reasoning_effort VARCHAR(16) NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (user_id, kind),
  CONSTRAINT fk_pref_user FOREIGN KEY (user_id) REFERENCES user_account (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ========== 授权、预占与计量 ==========
-- status: RESERVED / RUNNING / AWAITING_USAGE / PARTIALLY_SETTLED / RECONCILING / SETTLED / RELEASED
CREATE TABLE billing_authorization (
  id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  idempotency_key VARCHAR(100) NOT NULL,
  purpose VARCHAR(16) NOT NULL,
  project_id BIGINT NULL,
  message_id BIGINT NULL,
  plan_version_id BIGINT NULL,
  model_config_id BIGINT NOT NULL,
  price_version_id BIGINT NOT NULL,
  max_micro BIGINT NOT NULL,
  media_units INT NOT NULL DEFAULT 0,
  media_unit_price_micro BIGINT NOT NULL DEFAULT 0,
  status VARCHAR(20) NOT NULL,
  settled_text_micro BIGINT NOT NULL DEFAULT 0,
  settled_media_micro BIGINT NOT NULL DEFAULT 0,
  exact_text_points DECIMAL(38,18) NOT NULL DEFAULT 0,
  is_dev TINYINT(1) NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_authorization_idem (user_id, idempotency_key),
  KEY idx_authorization_project (project_id),
  CONSTRAINT fk_authorization_user FOREIGN KEY (user_id) REFERENCES user_account (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE reservation_allocation (
  id BIGINT NOT NULL AUTO_INCREMENT,
  authorization_id BIGINT NOT NULL,
  batch_id BIGINT NOT NULL,
  reserved_micro BIGINT NOT NULL,
  settled_micro BIGINT NOT NULL DEFAULT 0,
  released_micro BIGINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_allocation (authorization_id, batch_id),
  CONSTRAINT fk_allocation_auth FOREIGN KEY (authorization_id) REFERENCES billing_authorization (id),
  CONSTRAINT fk_allocation_batch FOREIGN KEY (batch_id) REFERENCES credit_batch (id),
  CONSTRAINT ck_allocation_bounds CHECK (settled_micro + released_micro <= reserved_micro)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- integrity: COMPLETE / MISSING / CONFLICT
CREATE TABLE usage_call (
  id BIGINT NOT NULL AUTO_INCREMENT,
  authorization_id BIGINT NOT NULL,
  business_request_id VARCHAR(120) NOT NULL,
  provider_request_id VARCHAR(120) NULL,
  model_code VARCHAR(64) NOT NULL,
  protocol VARCHAR(40) NOT NULL,
  mapping_version VARCHAR(40) NOT NULL,
  price_version_id BIGINT NOT NULL,
  raw_input BIGINT NULL,
  raw_output BIGINT NULL,
  raw_cache_read BIGINT NULL,
  raw_cache_write BIGINT NULL,
  uncached_input_tokens BIGINT NULL,
  output_tokens BIGINT NULL,
  cache_read_tokens BIGINT NULL,
  cache_write_tokens BIGINT NULL,
  exact_points DECIMAL(38,18) NULL,
  integrity VARCHAR(12) NOT NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_usage_request (business_request_id),
  KEY idx_usage_auth (authorization_id),
  CONSTRAINT fk_usage_auth FOREIGN KEY (authorization_id) REFERENCES billing_authorization (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- status: DELIVERED / FAILED / UNKNOWN
CREATE TABLE media_delivery_unit (
  id BIGINT NOT NULL AUTO_INCREMENT,
  authorization_id BIGINT NOT NULL,
  unit_key VARCHAR(160) NOT NULL,
  task_step_id BIGINT NULL,
  model_code VARCHAR(64) NOT NULL,
  unit_price_micro BIGINT NOT NULL,
  status VARCHAR(12) NOT NULL,
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_media_unit (unit_key),
  KEY idx_media_unit_auth (authorization_id),
  CONSTRAINT fk_media_unit_auth FOREIGN KEY (authorization_id) REFERENCES billing_authorization (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ========== 积分包、订单与支付 ==========
CREATE TABLE credit_package (
  id BIGINT NOT NULL AUTO_INCREMENT,
  code VARCHAR(32) NOT NULL,
  name VARCHAR(64) NOT NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_credit_package_code (code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE credit_package_version (
  id BIGINT NOT NULL AUTO_INCREMENT,
  package_id BIGINT NOT NULL,
  version_no INT NOT NULL,
  price_minor BIGINT NOT NULL,
  currency CHAR(3) NOT NULL,
  credit_micro BIGINT NOT NULL,
  enabled TINYINT(1) NOT NULL DEFAULT 1,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_package_version (package_id, version_no),
  CONSTRAINT fk_package_version_package FOREIGN KEY (package_id) REFERENCES credit_package (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- provider: NONE / DEV_SANDBOX / 实际通道代码；status: UNCONFIGURED / ACTIVE / DISABLED
CREATE TABLE payment_channel (
  channel VARCHAR(32) NOT NULL,
  provider VARCHAR(32) NOT NULL,
  status VARCHAR(16) NOT NULL,
  merchant_id VARCHAR(64) NULL,
  secret_env VARCHAR(100) NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (channel)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- order_type: CREDIT_PACKAGE / MEMBERSHIP；status 见会员详细方案 6.1
CREATE TABLE purchase_order (
  id BIGINT NOT NULL AUTO_INCREMENT,
  order_no VARCHAR(40) NOT NULL,
  user_id BIGINT NOT NULL,
  order_type VARCHAR(16) NOT NULL,
  sku_version_id BIGINT NOT NULL,
  sku_name VARCHAR(64) NOT NULL,
  amount_minor BIGINT NOT NULL,
  currency CHAR(3) NOT NULL,
  credit_micro BIGINT NOT NULL DEFAULT 0,
  channel VARCHAR(32) NOT NULL,
  merchant_id VARCHAR(64) NULL,
  provider_tx_id VARCHAR(100) NULL,
  status VARCHAR(24) NOT NULL,
  return_context VARCHAR(200) NULL,
  is_dev TINYINT(1) NOT NULL DEFAULT 0,
  expires_at DATETIME(3) NOT NULL,
  paid_at DATETIME(3) NULL,
  credited_at DATETIME(3) NULL,
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_order_no (order_no),
  UNIQUE KEY uk_order_provider_tx (channel, provider_tx_id),
  KEY idx_order_user (user_id, created_at),
  CONSTRAINT fk_order_user FOREIGN KEY (user_id) REFERENCES user_account (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE payment_callback_log (
  id BIGINT NOT NULL AUTO_INCREMENT,
  channel VARCHAR(32) NOT NULL,
  order_no VARCHAR(40) NULL,
  provider_tx_id VARCHAR(100) NULL,
  signature_ok TINYINT(1) NOT NULL,
  outcome VARCHAR(40) NOT NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  KEY idx_callback_order (order_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

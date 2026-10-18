-- 本机开发数据：仅 local 环境由 database\manage_db.py --with-dev-seed 执行，禁止用于部署环境。
-- 开发账号（仅本机）：管理员 admin / Vimix-Admin-2026；用户 demo / Vimix-Demo-2026。
-- 示例套餐、积分包与模型价格均为开发数据，未经真实成本测试，不构成商业配置。
SET NAMES utf8mb4;
SET @now = UTC_TIMESTAMP(3);

INSERT INTO admin_user (username, password_hash, display_name, permissions, created_at) VALUES
  ('admin', '$2b$10$HTK4pj0RcBtRyPB5RLqA0OUpB1llnYs/Xu0M412saVZvk650l0n1K', '本机管理员',
   'users,plans,credits,models,sources,tasks,channels,audit', @now);

INSERT INTO user_account (account_name, password_hash, nickname, status, is_dev, created_at, updated_at) VALUES
  ('demo', '$2b$10$MRL22nsAV3mHoDCXdjFEQO1VEeWXg5sUbPp7NhDnrhsnRmJE9IXpK', '陈一', 'ACTIVE', 1, @now, @now);
INSERT INTO user_setting (user_id, updated_at) SELECT id, @now FROM user_account WHERE account_name = 'demo';
INSERT INTO credit_account (user_id, updated_at) SELECT id, @now FROM user_account WHERE account_name = 'demo';

-- 本机开发通道：界面标注“开发通道”，验证码写入开发信箱表，不代表真实送达
UPDATE message_channel SET provider = 'DEV_MAILBOX', status = 'VERIFIED', sender = '本机开发信箱',
  last_test_at = @now, last_test_result = '开发信箱可写入', updated_at = @now;
UPDATE registration_method SET enabled = 1, updated_at = @now;
UPDATE payment_channel SET provider = 'DEV_SANDBOX', status = 'ACTIVE', merchant_id = 'dev-merchant',
  secret_env = 'VIMIX_DEV_PAYMENT_SECRET', updated_at = @now WHERE channel = 'ONLINE';

INSERT INTO membership_plan (code, name, level_rank, is_base, badge_color, created_at) VALUES
  ('PRO', '专业会员', 10, 0, '#C8963E', @now), ('STUDIO', '工作室会员', 20, 0, '#8A6D2B', @now);
INSERT INTO membership_plan_version (plan_id, version_no, price_minor, currency, period_days, creator_limit,
  asset_image_limit, asset_video_limit, asset_audio_limit, asset_text_limit,
  max_image_bytes, max_video_bytes, max_audio_bytes, max_video_seconds, max_audio_seconds, storage_bytes,
  work_retention_days, work_permanent, recovery_days, cycle_grant_micro, purchasable, enabled, created_at)
SELECT id, 1, 6800, 'CNY', 30, 20, 1000, 200, 200, 1000,
  20971520, 1073741824, 104857600, 600, 1800, 21474836480,
  30, 0, 30, 2000000000, 1, 1, @now FROM membership_plan WHERE code = 'PRO';
INSERT INTO membership_plan_version (plan_id, version_no, price_minor, currency, period_days, creator_limit,
  asset_image_limit, asset_video_limit, asset_audio_limit, asset_text_limit,
  max_image_bytes, max_video_bytes, max_audio_bytes, max_video_seconds, max_audio_seconds, storage_bytes,
  work_retention_days, work_permanent, recovery_days, cycle_grant_micro, purchasable, enabled, created_at)
SELECT id, 1, 19800, 'CNY', 30, 100, 5000, 1000, 1000, 5000,
  52428800, 2147483648, 209715200, 1800, 3600, 107374182400,
  NULL, 1, 30, 8000000000, 1, 1, @now FROM membership_plan WHERE code = 'STUDIO';

INSERT INTO credit_package (code, name, created_at) VALUES
  ('P500', '500 积分', @now), ('P2000', '2000 积分', @now), ('P6000', '6000 积分', @now);
INSERT INTO credit_package_version (package_id, version_no, price_minor, currency, credit_micro, enabled, created_at)
SELECT id, 1, 1000, 'CNY', 500000000, 1, @now FROM credit_package WHERE code = 'P500';
INSERT INTO credit_package_version (package_id, version_no, price_minor, currency, credit_micro, enabled, created_at)
SELECT id, 1, 3600, 'CNY', 2000000000, 1, @now FROM credit_package WHERE code = 'P2000';
INSERT INTO credit_package_version (package_id, version_no, price_minor, currency, credit_micro, enabled, created_at)
SELECT id, 1, 9800, 'CNY', 6000000000, 1, @now FROM credit_package WHERE code = 'P6000';

-- 开发模型路由：由宿主内置的“模拟结果”提供，is_dev=1，仅 local 环境可执行
INSERT INTO model_config (code, display_name, kind, protocol, provider, base_url, api_key_env, model_id,
  accepts_images, reasoning_efforts, context_window, max_output_tokens, input_types, max_duration_seconds,
  supports_cancel, usage_mapping_version, enabled, is_default, is_dev, created_at, updated_at) VALUES
  ('dev-text', '创作模型 A（开发模拟）', 'TEXT', 'openai-completions', 'dev-simulator', NULL, NULL, 'dev-text-sim',
   1, 'low,medium,high', 128000, 8192, 'text,image', NULL, 1, 'dev-sim-v1', 1, 1, 1, @now, @now),
  ('dev-image', '图片模型 A（开发模拟）', 'IMAGE', 'dev-image', 'dev-simulator', NULL, NULL, 'dev-image-sim',
   0, NULL, NULL, NULL, 'text,image', NULL, 0, NULL, 1, 1, 1, @now, @now),
  ('dev-video', '视频模型 A（开发模拟）', 'VIDEO', 'dev-video', 'dev-simulator', NULL, NULL, 'dev-video-sim',
   0, NULL, NULL, NULL, 'text,image,video', 15, 1, NULL, 1, 1, 1, @now, @now);

INSERT INTO model_price_version (model_config_id, version_no, rate_uncached_input, rate_output, rate_cache_read,
  rate_cache_write, unit_price_micro, cost_evidence, effective_at, enabled, created_at)
SELECT id, 1, 2.000000000000, 8.000000000000, 0.500000000000, 2.500000000000, NULL,
  '开发模拟价格，未经成本测试', @now, 1, @now FROM model_config WHERE code = 'dev-text';
INSERT INTO model_price_version (model_config_id, version_no, unit_price_micro, cost_evidence, effective_at, enabled, created_at)
SELECT id, 1, 4000000, '开发模拟价格，未经成本测试', @now, 1, @now FROM model_config WHERE code = 'dev-image';
INSERT INTO model_price_version (model_config_id, version_no, unit_price_micro, cost_evidence, effective_at, enabled, created_at)
SELECT id, 1, 30000000, '开发模拟价格，未经成本测试', @now, 1, @now FROM model_config WHERE code = 'dev-video';

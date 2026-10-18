-- 部署必需的初始配置：所有环境执行。商业数值、通道凭据由后台在真实测试后配置。
SET NAMES utf8mb4;
SET @now = UTC_TIMESTAMP(3);

-- 账号密码注册默认开放；邮箱／手机号通道未配置验证前不开放注册（PRD 6.6）
INSERT INTO registration_method (method, enabled, updated_at) VALUES
  ('PASSWORD', 1, @now), ('EMAIL', 0, @now), ('PHONE', 0, @now);

INSERT INTO message_channel (channel, provider, status, updated_at) VALUES
  ('EMAIL', 'NONE', 'UNCONFIGURED', @now), ('SMS', 'NONE', 'UNCONFIGURED', @now);

-- 6 位、5 分钟、60 秒间隔、5 次错误（PRD 6.6 自主规划默认）
INSERT INTO verification_policy (id, code_length, ttl_seconds, resend_seconds, max_attempts, updated_at)
VALUES (1, 6, 300, 60, 5, @now);

INSERT INTO payment_channel (channel, provider, status, updated_at) VALUES ('ONLINE', 'NONE', 'UNCONFIGURED', @now);

-- 基础账号权益：作品默认有效 7 天、恢复 30 天；容量为保守默认，可由后台调整
INSERT INTO membership_plan (code, name, level_rank, is_base, badge_color, created_at)
VALUES ('FREE', '免费', 0, 1, NULL, @now);
INSERT INTO membership_plan_version (plan_id, version_no, price_minor, currency, period_days, creator_limit,
  asset_image_limit, asset_video_limit, asset_audio_limit, asset_text_limit,
  max_image_bytes, max_video_bytes, max_audio_bytes, max_video_seconds, max_audio_seconds, storage_bytes,
  work_retention_days, work_permanent, recovery_days, cycle_grant_micro, purchasable, enabled, created_at)
SELECT id, 1, 0, 'CNY', 30, 3, 50, 10, 10, 50,
  10485760, 209715200, 52428800, 120, 300, 1073741824,
  7, 0, 30, 0, 0, 1, @now FROM membership_plan WHERE code = 'FREE';

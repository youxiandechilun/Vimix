-- 通用通道配置：邮件 SMTP、短信 HTTP 模板、易支付网关等非密钥参数（JSON）；密钥仍只存环境变量名。
ALTER TABLE message_channel ADD COLUMN config_json TEXT NULL AFTER secret_env;
ALTER TABLE payment_channel ADD COLUMN config_json TEXT NULL AFTER secret_env;

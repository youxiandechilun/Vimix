-- 邮件密码、授权码和短信 API Key 使用消息通道专用主密钥加密保存。
-- 旧 secret_env 在首次保存时读取并迁入密文，不在 SQL 中读取服务器秘密。
ALTER TABLE message_channel ADD COLUMN secret_ciphertext TEXT NULL AFTER secret_env;
ALTER TABLE message_channel ADD COLUMN config_version BIGINT NOT NULL DEFAULT 0 AFTER config_json;

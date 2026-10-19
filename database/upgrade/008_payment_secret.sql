-- 支付商户密钥以 AES-256-GCM 密文保存，主密钥在服务器私有文件中单独保管。
-- 不导入原 secret_env 所指环境变量；升级后请在后台重新填写商户密钥。
ALTER TABLE payment_channel ADD COLUMN secret_ciphertext TEXT NULL AFTER secret_env;

-- 取消管理员默认模型。保留历史列以兼容已发布的结构，不再读取或公开其值。
UPDATE model_config SET is_default = 0 WHERE is_default <> 0;

-- 旧 NULL 偏好表示“跟随管理员默认”，不代表用户选择本机 Whisper。
-- 迁移后：无行表示未选择；TRANSCRIPTION 的新 NULL 行表示明确选择本机 Whisper。
DELETE FROM user_model_preference WHERE model_config_id IS NULL;

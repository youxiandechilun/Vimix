-- 自动视频的输入依赖在用户确认时固定；准备出的首帧对象只允许绑定一次。
ALTER TABLE task_media_input
    ADD COLUMN source_step_id BIGINT NULL,
    ADD COLUMN input_mode VARCHAR(32) NOT NULL DEFAULT 'DIRECT',
    ADD INDEX idx_media_input_source_step (source_step_id);

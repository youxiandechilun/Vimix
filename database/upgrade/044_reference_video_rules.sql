-- 独立参考视频可保存规则，不为其创建或关联博主；已有博主规则及版本原样保留。
ALTER TABLE creator_rule
  MODIFY COLUMN creator_id BIGINT NULL,
  ADD COLUMN reference_video_id BIGINT NULL AFTER creator_id,
  ADD UNIQUE KEY uk_rule_reference_series (reference_video_id, series_name),
  ADD CONSTRAINT fk_rule_reference FOREIGN KEY (reference_video_id) REFERENCES reference_video (id) ON DELETE CASCADE,
  ADD CONSTRAINT ck_rule_source CHECK ((creator_id IS NOT NULL AND reference_video_id IS NULL)
    OR (creator_id IS NULL AND reference_video_id IS NOT NULL));

-- The original video binding contract allows 20,000 UTF-16 characters. Keep
-- supplementary-plane text without clipping or overflowing TEXT's byte limit.
ALTER TABLE plan_shot MODIFY COLUMN prompt MEDIUMTEXT NOT NULL;
ALTER TABLE task_media_input MODIFY COLUMN prompt MEDIUMTEXT NOT NULL;

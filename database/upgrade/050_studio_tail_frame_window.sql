-- Old cached tails used physical EOF; only a cache with the exact visible window may be reused.
ALTER TABLE project_studio_tail_frame ADD COLUMN visible_end_ms INT NULL AFTER aspect_ratio;

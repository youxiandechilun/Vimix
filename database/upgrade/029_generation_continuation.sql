-- 每次继续使用独立任务和授权，旧任务及其成功结果保持不变。
ALTER TABLE automatic_video_run DROP INDEX uk_auto_video_plan,
  ADD KEY idx_auto_video_plan (plan_version_id, created_at);
CREATE TABLE generation_continuation (
  source_task_id BIGINT NOT NULL PRIMARY KEY,
  task_id BIGINT NOT NULL,
  created_at DATETIME(3) NOT NULL,
  UNIQUE KEY uk_generation_continuation_task (task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- 复用已保存结果的候选指向原作品关系，文件仍按原作品期限授权。
CREATE TABLE generation_reused_candidate (
  candidate_id BIGINT NOT NULL PRIMARY KEY,
  source_candidate_id BIGINT NOT NULL,
  KEY idx_generation_reused_source (source_candidate_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

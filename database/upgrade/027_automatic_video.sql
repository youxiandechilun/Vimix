-- 一次确认后自动生成、连续续接与合成的持久关联；重试复用原生成/合成任务。
CREATE TABLE automatic_video_run (
  task_id BIGINT NOT NULL PRIMARY KEY,
  user_id BIGINT NOT NULL,
  project_id BIGINT NOT NULL,
  plan_version_id BIGINT NOT NULL,
  mode VARCHAR(16) NOT NULL,
  compose_task_id BIGINT NULL,
  state VARCHAR(16) NOT NULL DEFAULT 'WAITING',
  error_message VARCHAR(500) NULL,
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  UNIQUE KEY uk_auto_video_plan (plan_version_id),
  KEY idx_auto_video_state (state, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

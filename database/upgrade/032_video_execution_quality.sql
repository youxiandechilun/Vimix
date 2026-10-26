-- 已确认方案和旧任务保持原语义；新执行数据仅随新方案/新任务写入。
ALTER TABLE plan_shot ADD COLUMN execution_json JSON NULL;
ALTER TABLE task_media_input ADD COLUMN execution_json JSON NULL;

CREATE TABLE generation_quality_review (
  step_id BIGINT NOT NULL PRIMARY KEY,
  task_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  authorization_id BIGINT NOT NULL,
  model_id BIGINT NOT NULL,
  policy_json JSON NOT NULL,
  review_task_id BIGINT NULL,
  state VARCHAR(24) NOT NULL DEFAULT 'PENDING',
  report_json JSON NULL,
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  KEY idx_generation_quality_task (task_id, step_id),
  UNIQUE KEY uk_generation_quality_child (review_task_id),
  CONSTRAINT fk_generation_quality_step FOREIGN KEY (step_id) REFERENCES task_step (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

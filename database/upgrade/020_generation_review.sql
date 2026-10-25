-- 图片审核选择与分阶段生成输入快照，不改变历史执行和账单。
CREATE TABLE generation_review_selection (
  shot_id BIGINT NOT NULL,
  candidate_id BIGINT NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (shot_id),
  KEY idx_generation_review_candidate (candidate_id),
  CONSTRAINT fk_generation_review_shot FOREIGN KEY (shot_id) REFERENCES plan_shot (id) ON DELETE CASCADE,
  CONSTRAINT fk_generation_review_candidate FOREIGN KEY (candidate_id) REFERENCES candidate (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE task_media_input (
  step_id BIGINT NOT NULL,
  stage VARCHAR(8) NOT NULL,
  model_id BIGINT NOT NULL,
  prompt TEXT NOT NULL,
  duration_ms INT NOT NULL,
  shot_no INT NOT NULL,
  input_object_id BIGINT NULL,
  input_kind VARCHAR(8) NULL,
  source_candidate_id BIGINT NULL,
  reference_object_ids JSON NOT NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (step_id),
  KEY idx_task_media_input_object (input_object_id),
  KEY idx_task_media_input_candidate (source_candidate_id),
  CONSTRAINT fk_task_media_input_step FOREIGN KEY (step_id) REFERENCES task_step (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- A story outline is a text planning artifact, never a complete executable video plan.
CREATE TABLE project_outline (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL,
  project_id BIGINT NOT NULL,
  source_task_id BIGINT NOT NULL,
  source_context_json JSON NOT NULL,
  source_script LONGTEXT NOT NULL,
  body_json JSON NULL,
  detail_task_id BIGINT NULL,
  detailed_plan_id BIGINT NULL,
  created_at DATETIME(3) NOT NULL,
  saved_at DATETIME(3) NULL,
  updated_at DATETIME(3) NOT NULL,
  UNIQUE KEY uq_outline_source_task (source_task_id),
  KEY idx_outline_project (project_id,id),
  CONSTRAINT fk_outline_project FOREIGN KEY(project_id) REFERENCES project(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE project_outline_detail_attempt (
  outline_id BIGINT NOT NULL,
  client_key VARCHAR(64) NOT NULL,
  task_id BIGINT NOT NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY(outline_id,client_key),
  UNIQUE KEY uq_outline_detail_task(task_id),
  CONSTRAINT fk_outline_attempt FOREIGN KEY(outline_id) REFERENCES project_outline(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

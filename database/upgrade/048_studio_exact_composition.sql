-- Retain the exact authored shot identity across separate generation / retry batches.
CREATE TABLE project_studio_video_binding (
  shot_id BIGINT NOT NULL PRIMARY KEY,
  project_id BIGINT NOT NULL,
  studio_shot_id VARCHAR(100) NOT NULL,
  source_fingerprint CHAR(64) NOT NULL,
  created_at DATETIME(3) NOT NULL,
  KEY idx_studio_video_binding (project_id,studio_shot_id),
  CONSTRAINT fk_studio_video_shot FOREIGN KEY(shot_id) REFERENCES plan_shot(id) ON DELETE CASCADE,
  CONSTRAINT fk_studio_video_project FOREIGN KEY(project_id) REFERENCES project(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE project_studio_compose_input (
  task_id BIGINT NOT NULL PRIMARY KEY,
  user_id BIGINT NOT NULL,
  project_id BIGINT NOT NULL,
  client_key VARCHAR(64) NOT NULL,
  request_fingerprint CHAR(64) NOT NULL,
  source_revision BIGINT NOT NULL,
  aspect_ratio VARCHAR(10) NOT NULL,
  clips_json JSON NOT NULL,
  created_at DATETIME(3) NOT NULL,
  UNIQUE KEY uq_studio_compose_request (user_id,project_id,client_key),
  CONSTRAINT fk_studio_compose_task FOREIGN KEY(task_id) REFERENCES business_task(id) ON DELETE CASCADE,
  CONSTRAINT fk_studio_compose_project FOREIGN KEY(project_id) REFERENCES project(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

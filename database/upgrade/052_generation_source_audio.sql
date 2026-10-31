CREATE TABLE generation_source_audio (
  task_id BIGINT NOT NULL PRIMARY KEY,
  user_id BIGINT NOT NULL,
  project_id BIGINT NOT NULL,
  plan_id BIGINT NOT NULL,
  mode VARCHAR(24) NOT NULL,
  reference_id BIGINT NULL,
  source_object_id BIGINT NULL,
  source_sha256 CHAR(64) NULL,
  source_end_ms BIGINT NOT NULL,
  total_duration_ms BIGINT NOT NULL,
  policy_fingerprint CHAR(64) NOT NULL,
  windows_json JSON NOT NULL,
  created_at DATETIME(3) NOT NULL,
  CONSTRAINT fk_generation_source_audio_task FOREIGN KEY(task_id) REFERENCES business_task(id) ON DELETE CASCADE,
  KEY idx_generation_source_audio_owner(user_id,project_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

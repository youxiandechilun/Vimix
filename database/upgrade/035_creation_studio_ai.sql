-- AI suggestions are durable snapshots, never implicit edits to the user's current studio document.
CREATE TABLE project_studio_ai (
  task_id BIGINT NOT NULL PRIMARY KEY,
  project_id BIGINT NOT NULL,
  operation VARCHAR(16) NOT NULL,
  source_revision BIGINT NOT NULL,
  request_hash CHAR(64) NOT NULL,
  source_document JSON NOT NULL,
  result_json JSON NULL,
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  KEY idx_studio_ai_project (project_id, task_id),
  CONSTRAINT fk_studio_ai_project FOREIGN KEY (project_id) REFERENCES project (id) ON DELETE CASCADE,
  CONSTRAINT fk_studio_ai_task FOREIGN KEY (task_id) REFERENCES business_task (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

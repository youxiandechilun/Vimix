-- 项目音轨使用明确素材／候选引用；候选保留原有到期策略。
CREATE TABLE project_audio_settings (
  project_id BIGINT NOT NULL PRIMARY KEY,
  revision BIGINT NOT NULL DEFAULT 0,
  original_volume DECIMAL(5,3) NOT NULL DEFAULT 1,
  updated_at DATETIME(3) NOT NULL,
  CONSTRAINT fk_audio_settings_project FOREIGN KEY (project_id) REFERENCES project (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE project_audio_track (
  project_id BIGINT NOT NULL,
  track_id VARCHAR(64) NOT NULL,
  kind VARCHAR(8) NOT NULL,
  asset_id BIGINT NULL,
  candidate_id BIGINT NULL,
  object_id BIGINT NOT NULL,
  label VARCHAR(120) NOT NULL,
  source_start_ms BIGINT NOT NULL,
  source_end_ms BIGINT NOT NULL,
  project_start_ms BIGINT NOT NULL,
  project_end_ms BIGINT NOT NULL,
  volume DECIMAL(5,3) NOT NULL,
  loop_audio TINYINT(1) NOT NULL,
  fade_in_ms BIGINT NOT NULL,
  fade_out_ms BIGINT NOT NULL,
  muted TINYINT(1) NOT NULL,
  subtitles TINYINT(1) NOT NULL,
  sort_no INT NOT NULL,
  PRIMARY KEY (project_id, track_id),
  KEY idx_audio_track_object (object_id),
  CONSTRAINT fk_audio_track_project FOREIGN KEY (project_id) REFERENCES project (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 合成期间独立固定音轨文件，编辑／删除音轨不能使执行中的输入被清理。
CREATE TABLE task_audio_input (
  task_id BIGINT NOT NULL,
  object_id BIGINT NOT NULL,
  PRIMARY KEY (task_id, object_id),
  KEY idx_task_audio_object (object_id),
  CONSTRAINT fk_task_audio_task FOREIGN KEY (task_id) REFERENCES business_task (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE speech_request (
  task_id BIGINT NOT NULL PRIMARY KEY,
  fingerprint CHAR(64) NOT NULL,
  request_json JSON NOT NULL,
  CONSTRAINT fk_speech_request_task FOREIGN KEY (task_id) REFERENCES business_task (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

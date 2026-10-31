-- Local, bounded tempo adaptation of complete delivered speech; original requests and audio stay immutable.
CREATE TABLE speech_timing_adaptation (
  step_id BIGINT NOT NULL PRIMARY KEY,
  task_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  source_candidate_id BIGINT NOT NULL,
  source_work_candidate_id BIGINT NULL,
  source_object_id BIGINT NOT NULL,
  derived_object_id BIGINT NOT NULL,
  source_duration_ms BIGINT NOT NULL,
  window_duration_ms INT NOT NULL,
  derived_duration_ms BIGINT NOT NULL,
  tempo DECIMAL(10,6) NOT NULL,
  algorithm_version VARCHAR(32) NOT NULL,
  created_at DATETIME(3) NOT NULL,
  expires_at DATETIME(3) NOT NULL,
  KEY idx_speech_adaptation_task (task_id),
  KEY idx_speech_adaptation_source (source_object_id),
  KEY idx_speech_adaptation_derived (derived_object_id),
  KEY idx_speech_adaptation_expiry (expires_at, step_id),
  CONSTRAINT fk_speech_adaptation_step FOREIGN KEY (step_id) REFERENCES task_step(id) ON DELETE CASCADE,
  CONSTRAINT fk_speech_adaptation_source FOREIGN KEY (source_object_id) REFERENCES storage_object(id),
  CONSTRAINT fk_speech_adaptation_derived FOREIGN KEY (derived_object_id) REFERENCES storage_object(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

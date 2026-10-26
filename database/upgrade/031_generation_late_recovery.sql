-- 用户主动找回原请求的结果；原步骤和 WAIVED 账务不再打开。
CREATE TABLE generation_late_recovery (
  step_id BIGINT NOT NULL PRIMARY KEY,
  task_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  state VARCHAR(16) NOT NULL,
  claim_token VARCHAR(36) NULL,
  lease_until DATETIME(3) NULL,
  candidate_id BIGINT NULL,
  checked_at DATETIME(3) NOT NULL,
  retrieved_at DATETIME(3) NULL,
  message VARCHAR(500) NULL,
  UNIQUE KEY uk_late_recovery_candidate (candidate_id),
  KEY idx_late_recovery_task (task_id, state, lease_until)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

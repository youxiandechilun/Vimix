-- A bounded rework chain shares the original confirmed maximum, never a fresh open budget.
CREATE TABLE automatic_video_repair (
 root_task_id BIGINT NOT NULL PRIMARY KEY,user_id BIGINT NOT NULL,project_id BIGINT NOT NULL,root_plan_id BIGINT NOT NULL,
 stage VARCHAR(20) NOT NULL,max_micro BIGINT NOT NULL,spent_micro BIGINT NOT NULL DEFAULT 0,state VARCHAR(24) NOT NULL,
 canvas_revision VARCHAR(100) NOT NULL,audio_fingerprint CHAR(64) NOT NULL,models_json JSON NOT NULL,
 text_model_id BIGINT NOT NULL,text_price_version_id BIGINT NOT NULL,reasoning_effort VARCHAR(20) NULL,
 attempt_no INT NOT NULL DEFAULT 0,error_message VARCHAR(1000) NULL,created_at DATETIME(3) NOT NULL,updated_at DATETIME(3) NOT NULL,
 KEY idx_auto_repair_state(state,updated_at),CONSTRAINT fk_auto_repair_task FOREIGN KEY(root_task_id) REFERENCES business_task(id) ON DELETE CASCADE,
 CONSTRAINT fk_auto_repair_project FOREIGN KEY(project_id) REFERENCES project(id) ON DELETE CASCADE,
 CONSTRAINT chk_auto_repair_budget CHECK(max_micro>=0 AND spent_micro>=0 AND attempt_no BETWEEN 0 AND 2)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE automatic_video_repair_attempt (
 root_task_id BIGINT NOT NULL,attempt_no INT NOT NULL,state VARCHAR(24) NOT NULL,plan_task_id BIGINT NULL,corrected_plan_id BIGINT NULL,
 generation_task_id BIGINT NULL,compose_task_id BIGINT NULL,context_json JSON NOT NULL,error_message VARCHAR(1000) NULL,
 created_at DATETIME(3) NOT NULL,updated_at DATETIME(3) NOT NULL,PRIMARY KEY(root_task_id,attempt_no),
 UNIQUE KEY uq_auto_repair_plan_task(plan_task_id),UNIQUE KEY uq_auto_repair_corrected_plan(corrected_plan_id),UNIQUE KEY uq_auto_repair_generation(generation_task_id),
 CONSTRAINT fk_auto_repair_root FOREIGN KEY(root_task_id) REFERENCES automatic_video_repair(root_task_id) ON DELETE CASCADE,
 CONSTRAINT chk_auto_repair_attempt CHECK(attempt_no BETWEEN 1 AND 2)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

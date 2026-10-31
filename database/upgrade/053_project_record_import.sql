-- Cross-account imports create owned authoring data, never new execution or billing identities.
CREATE TABLE project_import_request (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 admin_id BIGINT NULL, source_user_id BIGINT NOT NULL, target_user_id BIGINT NOT NULL,
 request_key VARCHAR(64) NOT NULL, input_sha256 CHAR(64) NOT NULL, reason VARCHAR(500) NOT NULL,
 result_json JSON NULL, created_at DATETIME(3) NOT NULL,
 UNIQUE KEY uq_project_import_request(target_user_id,request_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE project_import_origin (
 target_project_id BIGINT NOT NULL PRIMARY KEY, request_id BIGINT NOT NULL,
 source_project_id BIGINT NOT NULL, source_user_id BIGINT NOT NULL, target_user_id BIGINT NOT NULL,
 mapping_json JSON NOT NULL, task_ids_json JSON NOT NULL, created_at DATETIME(3) NOT NULL,
 CONSTRAINT fk_project_import_target FOREIGN KEY(target_project_id) REFERENCES project(id) ON DELETE CASCADE,
 CONSTRAINT fk_project_import_request FOREIGN KEY(request_id) REFERENCES project_import_request(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE project_import_analysis_evidence (
 analysis_id BIGINT NOT NULL PRIMARY KEY, user_id BIGINT NOT NULL, reference_video_id BIGINT NOT NULL,
 source_analysis_id BIGINT NOT NULL, evidence_json JSON NOT NULL, evidence_sha256 CHAR(64) NOT NULL, created_at DATETIME(3) NOT NULL,
 CONSTRAINT fk_import_analysis FOREIGN KEY(analysis_id) REFERENCES video_analysis(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

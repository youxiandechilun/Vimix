-- 创作元素使用稳定身份，多角度素材属于同一元素；镜头关系限定到精确方案版本。
ALTER TABLE project_element_binding MODIFY element_id VARCHAR(64) NOT NULL;
CREATE TABLE project_canvas_element (
  project_id BIGINT NOT NULL,
  element_id VARCHAR(64) NOT NULL,
  element_type VARCHAR(12) NOT NULL,
  name VARCHAR(100) NOT NULL,
  description TEXT NULL,
  asset_ids_json JSON NOT NULL,
  plan_version_id BIGINT NULL,
  shot_nos_json JSON NOT NULL,
  author VARCHAR(8) NOT NULL,
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (project_id, element_id),
  CONSTRAINT fk_canvas_element_project FOREIGN KEY (project_id) REFERENCES project (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

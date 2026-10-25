-- 图片设计独立于视频方案；共享受控生成、报价与候选机制。
ALTER TABLE plan_version ADD COLUMN output_kind VARCHAR(24) NOT NULL DEFAULT 'VIDEO' AFTER confirmed_at;
CREATE TABLE image_design (
  id BIGINT NOT NULL AUTO_INCREMENT,
  project_id BIGINT NOT NULL,
  plan_version_id BIGINT NOT NULL,
  design_json JSON NOT NULL,
  replaced_by BIGINT NULL,
  created_at DATETIME(6) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_image_design_plan (plan_version_id),
  KEY idx_image_design_project (project_id, id),
  CONSTRAINT fk_image_design_project FOREIGN KEY (project_id) REFERENCES project (id) ON DELETE CASCADE,
  CONSTRAINT fk_image_design_plan FOREIGN KEY (plan_version_id) REFERENCES plan_version (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE agent_image_inspection (
  unit_id VARCHAR(64) NOT NULL,
  asset_id BIGINT NOT NULL,
  PRIMARY KEY (unit_id, asset_id),
  CONSTRAINT fk_image_inspection_unit FOREIGN KEY (unit_id) REFERENCES agent_unit (unit_id) ON DELETE CASCADE,
  CONSTRAINT fk_image_inspection_asset FOREIGN KEY (asset_id) REFERENCES asset (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

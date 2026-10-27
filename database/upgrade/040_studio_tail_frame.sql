-- A local decoded tail is a controlled image asset, independent from paid image generation.
CREATE TABLE project_studio_tail_frame (
  user_id BIGINT NOT NULL,
  project_id BIGINT NOT NULL,
  candidate_id BIGINT NOT NULL,
  aspect_ratio VARCHAR(8) NOT NULL,
  asset_id BIGINT NOT NULL,
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (user_id,candidate_id,aspect_ratio),
  KEY idx_studio_tail_project (project_id,candidate_id),
  KEY idx_studio_tail_asset (asset_id),
  CONSTRAINT fk_studio_tail_user FOREIGN KEY (user_id) REFERENCES user_account (id) ON DELETE CASCADE,
  CONSTRAINT fk_studio_tail_project FOREIGN KEY (project_id) REFERENCES project (id) ON DELETE CASCADE,
  CONSTRAINT fk_studio_tail_candidate FOREIGN KEY (candidate_id) REFERENCES candidate (id) ON DELETE CASCADE,
  CONSTRAINT fk_studio_tail_asset FOREIGN KEY (asset_id) REFERENCES asset (id) ON DELETE CASCADE,
  CONSTRAINT ck_studio_tail_ratio CHECK (aspect_ratio IN ('9:16','16:9'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

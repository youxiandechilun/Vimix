-- Frozen setting-image identity edges are separate from video continuity and mutable editor state.
CREATE TABLE project_studio_asset_plan_item (
  shot_id BIGINT NOT NULL,
  asset_key VARCHAR(100) NOT NULL,
  identity_source_shot_id BIGINT NULL,
  aspect_ratio VARCHAR(8) NOT NULL,
  PRIMARY KEY (shot_id),
  KEY idx_studio_asset_identity (identity_source_shot_id),
  CONSTRAINT fk_studio_asset_plan_shot FOREIGN KEY (shot_id) REFERENCES plan_shot (id) ON DELETE CASCADE,
  CONSTRAINT fk_studio_asset_identity_shot FOREIGN KEY (identity_source_shot_id) REFERENCES plan_shot (id) ON DELETE CASCADE,
  CONSTRAINT ck_studio_asset_ratio CHECK (aspect_ratio IN ('1:1','9:16','16:9','2:1','3:4','4:3'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

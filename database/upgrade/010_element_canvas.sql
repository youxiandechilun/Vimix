-- 元素画布：参考视频复刻项目中，用户对分析拆出的元素（人物、商品、场景、剧情、口播、音乐、音效）的替换选择。
-- action: KEEP 保留 / REPLACE 替换 / REMOVE 去掉；替换来源三选一：素材（图片／音频）、人物商品资料、文字（剧情改写、新口播文案）。
-- analysis_id 记录画布所依据的分析版本；分析更新后旧版本的绑定仍保留，界面提示按新版本重新确认。
CREATE TABLE project_element_binding (
  project_id BIGINT NOT NULL,
  element_id VARCHAR(8) NOT NULL,
  analysis_id BIGINT NOT NULL,
  element_type VARCHAR(12) NOT NULL,
  action VARCHAR(8) NOT NULL,
  asset_id BIGINT NULL,
  profile_id BIGINT NULL,
  text_value TEXT NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (project_id, element_id),
  CONSTRAINT fk_element_binding_project FOREIGN KEY (project_id) REFERENCES project (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

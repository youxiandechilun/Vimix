-- 五模块创作空间的自由编辑文档；收费执行仍使用既有冻结方案和授权链路。
CREATE TABLE project_studio_document (
  project_id BIGINT NOT NULL PRIMARY KEY,
  revision BIGINT NOT NULL DEFAULT 1,
  document_json JSON NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  CONSTRAINT fk_studio_document_project FOREIGN KEY (project_id) REFERENCES project (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 创作空间保留最多50000字的原剧本，避免UTF8中文超过TEXT的字节容量。
ALTER TABLE plan_version MODIFY COLUMN script_text MEDIUMTEXT NOT NULL;

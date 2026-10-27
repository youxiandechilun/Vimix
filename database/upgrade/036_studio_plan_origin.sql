CREATE TABLE project_studio_plan (
  plan_id BIGINT NOT NULL PRIMARY KEY,
  CONSTRAINT fk_studio_plan FOREIGN KEY (plan_id) REFERENCES plan_version (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- IMAGE 方案仅由创作空间创建；历史 VIDEO 同时来自工作台和工坊，不能安全推断。
INSERT INTO project_studio_plan (plan_id)
SELECT id FROM plan_version WHERE output_kind = 'IMAGE';

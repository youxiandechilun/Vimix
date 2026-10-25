-- 归档是聊天收纳，不删除项目、不取消任务、不改变消息或文件保留期限。
CREATE TABLE project_archive (
  project_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  archived_at DATETIME(3) NOT NULL,
  PRIMARY KEY (project_id),
  KEY idx_project_archive_user (user_id, archived_at, project_id),
  CONSTRAINT fk_project_archive_project FOREIGN KEY (project_id) REFERENCES project (id) ON DELETE CASCADE,
  CONSTRAINT fk_project_archive_user FOREIGN KEY (user_id) REFERENCES user_account (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 同一用户、同一请求只产生一个分叉。源项目ID保留作请求内容校验，不引用或操作原任务。
-- target_project_id 在同一事务内完成复制后填写；失败会回滚请求与全部副本。
CREATE TABLE project_fork_request (
  user_id BIGINT NOT NULL,
  idempotency_key CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  source_project_id BIGINT NOT NULL,
  target_project_id BIGINT NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (user_id, idempotency_key),
  KEY idx_project_fork_target (target_project_id),
  CONSTRAINT fk_project_fork_user FOREIGN KEY (user_id) REFERENCES user_account (id),
  CONSTRAINT fk_project_fork_target FOREIGN KEY (target_project_id) REFERENCES project (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

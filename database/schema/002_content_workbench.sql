-- Vimix 资料、资产、作品、工作台与任务结构（MySQL 8.0，utf8mb4，DATETIME(3) 为 UTC）。

SET NAMES utf8mb4;

-- ========== 文件对象 ==========
-- 同一用户同一内容只存一份物理对象；scope: PERSISTENT / TEMPORARY
CREATE TABLE storage_object (
  id BIGINT NOT NULL AUTO_INCREMENT,
  owner_user_id BIGINT NOT NULL,
  scope VARCHAR(12) NOT NULL,
  sha256 CHAR(64) NOT NULL,
  size_bytes BIGINT NOT NULL,
  mime_type VARCHAR(100) NOT NULL,
  storage_key VARCHAR(200) NOT NULL,
  width INT NULL,
  height INT NULL,
  duration_ms BIGINT NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_object_owner_hash (owner_user_id, scope, sha256),
  UNIQUE KEY uk_object_key (storage_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ========== 数据源连接 ==========
CREATE TABLE source_connection (
  id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  platform VARCHAR(16) NOT NULL,
  status VARCHAR(16) NOT NULL,
  credential_cipher TEXT NOT NULL,
  user_agent VARCHAR(300) NULL,
  created_at DATETIME(3) NOT NULL,
  verified_at DATETIME(3) NULL,
  revoked_at DATETIME(3) NULL,
  PRIMARY KEY (id),
  KEY idx_source_connection_user (user_id, platform),
  CONSTRAINT fk_source_connection_user FOREIGN KEY (user_id) REFERENCES user_account (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ========== 博主库 ==========
CREATE TABLE creator (
  id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  platform VARCHAR(16) NOT NULL,
  source_uid VARCHAR(128) NOT NULL,
  nickname VARCHAR(100) NOT NULL,
  signature VARCHAR(500) NULL,
  home_url VARCHAR(500) NOT NULL,
  avatar_object_id BIGINT NULL,
  follower_count BIGINT NULL,
  video_count BIGINT NULL,
  category VARCHAR(64) NULL,
  sync_status VARCHAR(16) NOT NULL,
  synced_at DATETIME(3) NULL,
  is_dev TINYINT(1) NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_creator_source (user_id, platform, source_uid),
  CONSTRAINT fk_creator_user FOREIGN KEY (user_id) REFERENCES user_account (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE creator_tag (
  id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  name VARCHAR(32) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_creator_tag (user_id, name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE creator_tag_link (
  creator_id BIGINT NOT NULL,
  tag_id BIGINT NOT NULL,
  PRIMARY KEY (creator_id, tag_id),
  CONSTRAINT fk_tag_link_creator FOREIGN KEY (creator_id) REFERENCES creator (id) ON DELETE CASCADE,
  CONSTRAINT fk_tag_link_tag FOREIGN KEY (tag_id) REFERENCES creator_tag (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- stop_reason: COMPLETED_RANGE / NO_MORE / LOGIN_REQUIRED / RATE_LIMITED / CURSOR_STALLED / FAILED / CAPACITY
CREATE TABLE creator_sync_job (
  id BIGINT NOT NULL AUTO_INCREMENT,
  creator_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  requested_pages INT NOT NULL,
  status VARCHAR(16) NOT NULL,
  fetched_count INT NOT NULL DEFAULT 0,
  new_count INT NOT NULL DEFAULT 0,
  earliest_published_at DATETIME(3) NULL,
  latest_published_at DATETIME(3) NULL,
  next_cursor VARCHAR(200) NULL,
  has_more TINYINT(1) NULL,
  stop_reason VARCHAR(24) NULL,
  error_message VARCHAR(300) NULL,
  source_name VARCHAR(40) NOT NULL,
  started_at DATETIME(3) NOT NULL,
  finished_at DATETIME(3) NULL,
  PRIMARY KEY (id),
  KEY idx_sync_job_creator (creator_id, started_at),
  CONSTRAINT fk_sync_job_creator FOREIGN KEY (creator_id) REFERENCES creator (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ========== 参考视频与评论 ==========
CREATE TABLE reference_video (
  id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  creator_id BIGINT NULL,
  platform VARCHAR(16) NOT NULL,
  source_video_id VARCHAR(64) NOT NULL,
  source_author_uid VARCHAR(128) NULL,
  source_author_name VARCHAR(100) NULL,
  title VARCHAR(300) NOT NULL,
  description TEXT NULL,
  share_url VARCHAR(500) NOT NULL,
  cover_object_id BIGINT NULL,
  media_object_id BIGINT NULL,
  media_status VARCHAR(16) NOT NULL,
  duration_ms BIGINT NULL,
  published_at DATETIME(3) NULL,
  like_count BIGINT NULL,
  comment_count BIGINT NULL,
  share_count BIGINT NULL,
  collect_count BIGINT NULL,
  metrics_fetched_at DATETIME(3) NULL,
  content_type VARCHAR(32) NULL,
  series_name VARCHAR(64) NULL,
  analysis_status VARCHAR(16) NOT NULL,
  is_dev TINYINT(1) NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_reference_source (user_id, platform, source_video_id),
  KEY idx_reference_creator (creator_id, published_at),
  CONSTRAINT fk_reference_user FOREIGN KEY (user_id) REFERENCES user_account (id),
  CONSTRAINT fk_reference_creator FOREIGN KEY (creator_id) REFERENCES creator (id) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- creator_reply_basis: ID_MATCH / UNKNOWN；is_creator_reply 为空表示无法确认
CREATE TABLE reference_comment (
  id BIGINT NOT NULL AUTO_INCREMENT,
  reference_video_id BIGINT NOT NULL,
  source_comment_id VARCHAR(64) NOT NULL,
  parent_source_comment_id VARCHAR(64) NULL,
  author_uid VARCHAR(128) NULL,
  author_name VARCHAR(100) NULL,
  content TEXT NOT NULL,
  like_count BIGINT NULL,
  reply_count BIGINT NULL,
  commented_at DATETIME(3) NULL,
  fetched_at DATETIME(3) NOT NULL,
  is_creator_reply TINYINT(1) NULL,
  creator_reply_basis VARCHAR(12) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_comment_source (reference_video_id, source_comment_id),
  KEY idx_comment_parent (reference_video_id, parent_source_comment_id),
  CONSTRAINT fk_comment_video FOREIGN KEY (reference_video_id) REFERENCES reference_video (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- parent_key 为空串表示顶层评论分页
CREATE TABLE comment_fetch_state (
  reference_video_id BIGINT NOT NULL,
  parent_key VARCHAR(64) NOT NULL,
  next_cursor VARCHAR(200) NULL,
  has_more TINYINT(1) NULL,
  fetched_count INT NOT NULL,
  sort_basis VARCHAR(32) NOT NULL,
  fetched_at DATETIME(3) NOT NULL,
  PRIMARY KEY (reference_video_id, parent_key),
  CONSTRAINT fk_fetch_state_video FOREIGN KEY (reference_video_id) REFERENCES reference_video (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ========== 分析与规则 ==========
-- report_json 为经校验的结构化分析文档（VideoAnalysisReport）
CREATE TABLE video_analysis (
  id BIGINT NOT NULL AUTO_INCREMENT,
  reference_video_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  version_no INT NOT NULL,
  status VARCHAR(16) NOT NULL,
  content_type VARCHAR(32) NULL,
  summary VARCHAR(1000) NULL,
  report_json MEDIUMTEXT NULL,
  model_code VARCHAR(64) NULL,
  task_id BIGINT NULL,
  edited_by_user TINYINT(1) NOT NULL DEFAULT 0,
  is_dev TINYINT(1) NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_analysis_version (reference_video_id, version_no),
  CONSTRAINT fk_analysis_video FOREIGN KEY (reference_video_id) REFERENCES reference_video (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE creator_rule (
  id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  creator_id BIGINT NOT NULL,
  series_name VARCHAR(64) NOT NULL,
  current_version_id BIGINT NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_rule_series (creator_id, series_name),
  CONSTRAINT fk_rule_creator FOREIGN KEY (creator_id) REFERENCES creator (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- body_json 为 CreatorRuleBody；status: DRAFT / ADOPTED / SUPERSEDED
CREATE TABLE creator_rule_version (
  id BIGINT NOT NULL AUTO_INCREMENT,
  rule_id BIGINT NOT NULL,
  version_no INT NOT NULL,
  status VARCHAR(16) NOT NULL,
  body_json MEDIUMTEXT NOT NULL,
  skill_markdown MEDIUMTEXT NOT NULL,
  sample_count INT NOT NULL,
  author VARCHAR(8) NOT NULL,
  is_dev TINYINT(1) NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_rule_version (rule_id, version_no),
  CONSTRAINT fk_rule_version_rule FOREIGN KEY (rule_id) REFERENCES creator_rule (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE rule_version_sample (
  rule_version_id BIGINT NOT NULL,
  analysis_id BIGINT NOT NULL,
  PRIMARY KEY (rule_version_id, analysis_id),
  CONSTRAINT fk_rule_sample_version FOREIGN KEY (rule_version_id) REFERENCES creator_rule_version (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ========== 永久素材 ==========
-- asset_type: IMAGE / VIDEO / AUDIO / TEXT；source: UPLOAD / WORK_MOVE
CREATE TABLE asset (
  id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  asset_type VARCHAR(8) NOT NULL,
  name VARCHAR(120) NOT NULL,
  description VARCHAR(500) NULL,
  object_id BIGINT NULL,
  text_content MEDIUMTEXT NULL,
  source VARCHAR(12) NOT NULL,
  source_work_id BIGINT NULL,
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  KEY idx_asset_user_type (user_id, asset_type, id),
  CONSTRAINT fk_asset_user FOREIGN KEY (user_id) REFERENCES user_account (id),
  CONSTRAINT fk_asset_object FOREIGN KEY (object_id) REFERENCES storage_object (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- profile_type: PERSON / PRODUCT
CREATE TABLE asset_profile (
  id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  profile_type VARCHAR(8) NOT NULL,
  name VARCHAR(64) NOT NULL,
  description VARCHAR(1000) NULL,
  facts_text VARCHAR(2000) NULL,
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  KEY idx_profile_user (user_id, profile_type),
  CONSTRAINT fk_profile_user FOREIGN KEY (user_id) REFERENCES user_account (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE asset_profile_item (
  profile_id BIGINT NOT NULL,
  asset_id BIGINT NOT NULL,
  angle_label VARCHAR(32) NULL,
  sort_no INT NOT NULL,
  PRIMARY KEY (profile_id, asset_id),
  CONSTRAINT fk_profile_item_profile FOREIGN KEY (profile_id) REFERENCES asset_profile (id) ON DELETE CASCADE,
  CONSTRAINT fk_profile_item_asset FOREIGN KEY (asset_id) REFERENCES asset (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 上传会话：预占数量与空间，失败／取消释放
CREATE TABLE upload_session (
  id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  asset_type VARCHAR(8) NOT NULL,
  file_name VARCHAR(200) NOT NULL,
  declared_bytes BIGINT NOT NULL,
  status VARCHAR(12) NOT NULL,
  asset_id BIGINT NULL,
  error_code VARCHAR(40) NULL,
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  KEY idx_upload_user_status (user_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ========== 创作项目 ==========
-- mode: SAME_STYLE / REFERENCE；replace_mode: NONE / PERSON / PRODUCT / BOTH
CREATE TABLE project (
  id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  creator_id BIGINT NULL,
  mode VARCHAR(12) NOT NULL,
  replace_mode VARCHAR(8) NOT NULL DEFAULT 'NONE',
  title VARCHAR(100) NOT NULL,
  status VARCHAR(20) NOT NULL,
  reference_video_id BIGINT NULL,
  rule_version_id BIGINT NULL,
  draft_text TEXT NULL,
  text_model_id BIGINT NULL,
  reasoning_effort VARCHAR(16) NULL,
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  KEY idx_project_user_creator (user_id, creator_id, updated_at),
  CONSTRAINT fk_project_user FOREIGN KEY (user_id) REFERENCES user_account (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- item_type: REFERENCE / ANALYSIS / RULE / ASSET / PROFILE
CREATE TABLE project_selection (
  project_id BIGINT NOT NULL,
  item_type VARCHAR(12) NOT NULL,
  item_id BIGINT NOT NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (project_id, item_type, item_id),
  CONSTRAINT fk_selection_project FOREIGN KEY (project_id) REFERENCES project (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- role: USER / AGENT；kind: TEXT / PLAN / TASK / NOTICE；payload_json 为对应卡片模型
CREATE TABLE project_message (
  id BIGINT NOT NULL AUTO_INCREMENT,
  project_id BIGINT NOT NULL,
  role VARCHAR(8) NOT NULL,
  kind VARCHAR(8) NOT NULL,
  content TEXT NOT NULL,
  payload_json TEXT NULL,
  client_message_id VARCHAR(64) NULL,
  status VARCHAR(16) NOT NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_message_client (project_id, client_message_id),
  KEY idx_message_project (project_id, id),
  CONSTRAINT fk_message_project FOREIGN KEY (project_id) REFERENCES project (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- status: DRAFT / CONFIRMED / SUPERSEDED
CREATE TABLE plan_version (
  id BIGINT NOT NULL AUTO_INCREMENT,
  project_id BIGINT NOT NULL,
  version_no INT NOT NULL,
  status VARCHAR(12) NOT NULL,
  title VARCHAR(100) NOT NULL,
  topic VARCHAR(300) NULL,
  script_text TEXT NOT NULL,
  voice_plan VARCHAR(1000) NULL,
  subtitle_plan VARCHAR(1000) NULL,
  keep_notes VARCHAR(1000) NULL,
  change_notes VARCHAR(1000) NULL,
  author VARCHAR(8) NOT NULL,
  is_dev TINYINT(1) NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL,
  confirmed_at DATETIME(3) NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_plan_version (project_id, version_no),
  CONSTRAINT fk_plan_project FOREIGN KEY (project_id) REFERENCES project (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- generation_method: TEXT_TO_IMAGE / IMAGE_EDIT / IMAGE_TO_VIDEO / VIDEO_TO_VIDEO / TEXT_TO_VIDEO
CREATE TABLE plan_shot (
  id BIGINT NOT NULL AUTO_INCREMENT,
  plan_version_id BIGINT NOT NULL,
  shot_no INT NOT NULL,
  duration_ms INT NOT NULL,
  visual VARCHAR(1000) NOT NULL,
  copy_text VARCHAR(1000) NULL,
  subtitle VARCHAR(500) NULL,
  audio_note VARCHAR(500) NULL,
  generation_method VARCHAR(16) NOT NULL,
  prompt TEXT NOT NULL,
  source_range VARCHAR(40) NULL,
  needs_update TINYINT(1) NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_plan_shot (plan_version_id, shot_no),
  CONSTRAINT fk_shot_plan FOREIGN KEY (plan_version_id) REFERENCES plan_version (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE plan_shot_asset (
  shot_id BIGINT NOT NULL,
  asset_id BIGINT NOT NULL,
  role VARCHAR(16) NOT NULL,
  PRIMARY KEY (shot_id, asset_id),
  CONSTRAINT fk_shot_asset_shot FOREIGN KEY (shot_id) REFERENCES plan_shot (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 重复任务直接出片配置（用户主动开启）
CREATE TABLE repeat_config (
  project_id BIGINT NOT NULL,
  enabled TINYINT(1) NOT NULL,
  plan_version_id BIGINT NOT NULL,
  image_model_id BIGINT NULL,
  video_model_id BIGINT NULL,
  max_micro BIGINT NOT NULL,
  pause_on_missing_asset TINYINT(1) NOT NULL DEFAULT 1,
  pause_on_capability_change TINYINT(1) NOT NULL DEFAULT 1,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (project_id),
  CONSTRAINT fk_repeat_project FOREIGN KEY (project_id) REFERENCES project (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ========== 任务、步骤与候选 ==========
-- task_type: CHAT / ANALYSIS / DISTILL / GENERATE / REDO_SHOT / COMPOSE / SYNC
-- status: QUEUED / RUNNING / PARTIAL / SUCCEEDED / FAILED / UNKNOWN / CANCEL_REQUESTED / CANCELLED
CREATE TABLE business_task (
  id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  project_id BIGINT NULL,
  message_id BIGINT NULL,
  task_type VARCHAR(12) NOT NULL,
  status VARCHAR(20) NOT NULL,
  idempotency_key VARCHAR(100) NOT NULL,
  plan_version_id BIGINT NULL,
  reference_video_id BIGINT NULL,
  authorization_id BIGINT NULL,
  model_config_id BIGINT NULL,
  price_version_id BIGINT NULL,
  progress_done INT NULL,
  progress_total INT NULL,
  sdk_unit_id VARCHAR(64) NULL,
  sdk_run_id VARCHAR(64) NULL,
  error_code VARCHAR(40) NULL,
  error_message VARCHAR(500) NULL,
  is_dev TINYINT(1) NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_task_idem (user_id, idempotency_key),
  KEY idx_task_project (project_id, id),
  KEY idx_task_status (status, updated_at),
  CONSTRAINT fk_task_user FOREIGN KEY (user_id) REFERENCES user_account (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE task_step (
  id BIGINT NOT NULL AUTO_INCREMENT,
  task_id BIGINT NOT NULL,
  step_no INT NOT NULL,
  step_type VARCHAR(20) NOT NULL,
  shot_id BIGINT NULL,
  status VARCHAR(20) NOT NULL,
  provider_code VARCHAR(40) NULL,
  provider_task_id VARCHAR(120) NULL,
  error_code VARCHAR(40) NULL,
  error_message VARCHAR(500) NULL,
  started_at DATETIME(3) NULL,
  finished_at DATETIME(3) NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_task_step (task_id, step_no),
  CONSTRAINT fk_step_task FOREIGN KEY (task_id) REFERENCES business_task (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- status: PENDING / AVAILABLE / DISCARDED / EXPIRED / SAVED；从生成完成起最长 24 小时
CREATE TABLE candidate (
  id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  project_id BIGINT NOT NULL,
  task_id BIGINT NOT NULL,
  step_id BIGINT NULL,
  shot_no INT NULL,
  kind VARCHAR(8) NOT NULL,
  title VARCHAR(100) NOT NULL,
  object_id BIGINT NULL,
  text_content MEDIUMTEXT NULL,
  status VARCHAR(12) NOT NULL,
  selected_for_compose TINYINT(1) NOT NULL DEFAULT 0,
  is_dev TINYINT(1) NOT NULL DEFAULT 0,
  generated_at DATETIME(3) NOT NULL,
  expires_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  KEY idx_candidate_project (project_id, task_id),
  KEY idx_candidate_expiry (status, expires_at),
  CONSTRAINT fk_candidate_task FOREIGN KEY (task_id) REFERENCES business_task (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ========== 最终作品 ==========
-- status: ACTIVE / PERMANENT / RECOVERABLE / PURGE_PENDING / PURGED / USER_DELETED / MOVED
CREATE TABLE final_work (
  id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  work_type VARCHAR(8) NOT NULL,
  title VARCHAR(100) NOT NULL,
  object_id BIGINT NULL,
  text_content MEDIUMTEXT NULL,
  source_group_key VARCHAR(160) NOT NULL,
  source_group_name VARCHAR(100) NOT NULL,
  source_creator_id BIGINT NULL,
  source_reference_video_id BIGINT NULL,
  project_id BIGINT NULL,
  candidate_id BIGINT NULL,
  saved_at DATETIME(3) NOT NULL,
  expires_at DATETIME(3) NULL,
  permanent TINYINT(1) NOT NULL,
  grace_days INT NOT NULL,
  purge_at DATETIME(3) NULL,
  retention_plan_version_id BIGINT NULL,
  status VARCHAR(16) NOT NULL,
  moved_asset_id BIGINT NULL,
  version BIGINT NOT NULL DEFAULT 0,
  is_dev TINYINT(1) NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_work_candidate (user_id, candidate_id),
  KEY idx_work_group (user_id, source_group_key, work_type),
  KEY idx_work_expiry (status, expires_at),
  CONSTRAINT fk_work_user FOREIGN KEY (user_id) REFERENCES user_account (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE work_event (
  id BIGINT NOT NULL AUTO_INCREMENT,
  work_id BIGINT NOT NULL,
  event_type VARCHAR(16) NOT NULL,
  old_expires_at DATETIME(3) NULL,
  new_expires_at DATETIME(3) NULL,
  old_purge_at DATETIME(3) NULL,
  new_purge_at DATETIME(3) NULL,
  operator VARCHAR(64) NOT NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  KEY idx_work_event_work (work_id),
  CONSTRAINT fk_work_event_work FOREIGN KEY (work_id) REFERENCES final_work (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ========== 站内提醒 ==========
CREATE TABLE notification (
  id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  event_type VARCHAR(32) NOT NULL,
  object_type VARCHAR(16) NOT NULL,
  object_id BIGINT NOT NULL,
  dedup_key VARCHAR(160) NOT NULL,
  title VARCHAR(100) NOT NULL,
  body VARCHAR(300) NOT NULL,
  created_at DATETIME(3) NOT NULL,
  read_at DATETIME(3) NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_notification_dedup (dedup_key),
  KEY idx_notification_user (user_id, created_at),
  CONSTRAINT fk_notification_user FOREIGN KEY (user_id) REFERENCES user_account (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ========== SDK 有界工作单元登记 ==========
-- 业务任务 ↔ 宿主单元映射；令牌只存摘要。status: STARTING / RUNNING / COMPLETED / FAILED / CANCELLED
CREATE TABLE agent_unit (
  unit_id VARCHAR(64) NOT NULL,
  user_id BIGINT NOT NULL,
  task_id BIGINT NOT NULL,
  project_id BIGINT NULL,
  purpose VARCHAR(12) NOT NULL,
  token_hash CHAR(64) NOT NULL,
  status VARCHAR(16) NOT NULL,
  reference_video_id BIGINT NULL,
  creator_id BIGINT NULL,
  saved_plan_id BIGINT NULL,
  saved_analysis_id BIGINT NULL,
  saved_rule_version_id BIGINT NULL,
  agent_message_id BIGINT NULL,
  sdk_run_id VARCHAR(64) NULL,
  cleaned TINYINT(1) NOT NULL DEFAULT 0,
  progress_text VARCHAR(200) NULL,
  created_at DATETIME(3) NOT NULL,
  finished_at DATETIME(3) NULL,
  PRIMARY KEY (unit_id),
  KEY idx_agent_unit_task (task_id),
  CONSTRAINT fk_agent_unit_task FOREIGN KEY (task_id) REFERENCES business_task (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 一个生成任务可能同时使用图片与视频两个模型，各自独立授权与价格快照
CREATE TABLE task_authorization (
  task_id BIGINT NOT NULL,
  media_kind VARCHAR(8) NOT NULL,
  authorization_id BIGINT NOT NULL,
  PRIMARY KEY (task_id, media_kind),
  CONSTRAINT fk_task_auth_task FOREIGN KEY (task_id) REFERENCES business_task (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

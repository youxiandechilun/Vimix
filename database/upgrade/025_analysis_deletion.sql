-- 报告退出资料目录，历史规则、项目选用与任务计费仍保留原版本依据。
ALTER TABLE video_analysis
  ADD COLUMN deleted_at DATETIME(3) NULL,
  ADD KEY idx_analysis_visible (user_id, reference_video_id, deleted_at, version_no);

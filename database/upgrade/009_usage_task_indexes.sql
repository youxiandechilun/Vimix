-- 后台使用记录详情按计费授权反查执行任务；分别覆盖直接关联与媒体任务关联。
ALTER TABLE business_task
  ADD INDEX idx_task_authorization (authorization_id, id);

ALTER TABLE task_authorization
  ADD INDEX idx_task_auth_authorization (authorization_id, task_id);

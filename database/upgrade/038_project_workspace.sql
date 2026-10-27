-- 持久记录创建来源；普通工作台接口保持默认值，空白工坊项目由新建请求明确指定。
ALTER TABLE project ADD COLUMN workspace VARCHAR(16) NOT NULL DEFAULT 'WORKBENCH';
ALTER TABLE project ADD CONSTRAINT chk_project_workspace CHECK (workspace IN ('WORKBENCH', 'STUDIO'));
CREATE INDEX idx_project_workspace_user_updated ON project (user_id, workspace, updated_at, id);

-- 旧版项目曾共用记录：只回填有明确工坊内容且没有真实聊天的项目。
-- 早期未标记的 VIDEO 方案既可能来自工坊也可能来自工作台，不能据此猜测来源。
-- 混合历史项目保持 WORKBENCH，已有文档、方案、任务、作品与素材完全保留。
UPDATE project p
SET p.workspace='STUDIO'
WHERE (EXISTS(SELECT 1 FROM project_studio_document d WHERE d.project_id=p.id)
  OR EXISTS(SELECT 1 FROM plan_version v JOIN project_studio_plan sp ON sp.plan_id=v.id WHERE v.project_id=p.id)
  OR EXISTS(SELECT 1 FROM project_studio_ai a WHERE a.project_id=p.id))
  AND NOT EXISTS(SELECT 1 FROM project_message m WHERE m.project_id=p.id AND m.role='USER')
  AND NOT EXISTS(SELECT 1 FROM business_task t WHERE t.project_id=p.id AND t.task_type='CHAT');

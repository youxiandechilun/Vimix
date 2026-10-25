-- 工作台的同风格／自主创作设置不依附参考分析；NULL 表示项目整体创作要求。
-- 既有参考分析绑定保留原版本 ID，不改写既有选择。
ALTER TABLE project_element_binding MODIFY COLUMN analysis_id BIGINT NULL;

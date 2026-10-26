-- 视频方案画幅属于不可变版本，生成输入在用户确认时冻结。
ALTER TABLE plan_version ADD COLUMN aspect_ratio VARCHAR(16) NOT NULL DEFAULT '9:16';
ALTER TABLE task_media_input ADD COLUMN aspect_ratio VARCHAR(16) NOT NULL DEFAULT '9:16';

-- 历史独立图片设计保持原有画幅，不能被默认视频竖屏规格覆盖。
UPDATE task_media_input i
JOIN task_step s ON s.id=i.step_id
JOIN plan_shot p ON p.id=s.shot_id
JOIN image_design d ON d.plan_version_id=p.plan_version_id
SET i.aspect_ratio=JSON_UNQUOTE(JSON_EXTRACT(d.design_json,'$.aspectRatio'))
WHERE JSON_UNQUOTE(JSON_EXTRACT(d.design_json,'$.aspectRatio')) IN ('1:1','9:16','16:9');

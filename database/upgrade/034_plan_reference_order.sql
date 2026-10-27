-- 提示词中的图1、图2必须与用户选定的实际参考图顺序一致。
-- 旧记录未保存输入次序，默认0并按asset_id稳定排序；不猜测旧输入顺序。
ALTER TABLE plan_shot_asset ADD COLUMN reference_order INT NOT NULL DEFAULT 0;
CREATE INDEX idx_shot_reference_order ON plan_shot_asset (shot_id, reference_order, asset_id);

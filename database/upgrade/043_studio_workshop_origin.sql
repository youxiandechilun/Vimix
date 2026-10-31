-- Persist the generation entry point, separating creative settings/storyboards from media.
ALTER TABLE project_studio_plan ADD COLUMN workshop VARCHAR(12) NOT NULL DEFAULT 'CREATIVE',
  ADD CONSTRAINT ck_studio_plan_workshop CHECK (workshop IN ('CREATIVE','MEDIA'));
-- A legacy media-plan stored its exact prompt as script_text on every shot.
UPDATE project_studio_plan sp JOIN plan_version p ON p.id=sp.plan_id
SET sp.workshop='MEDIA'
WHERE p.script_text IS NOT NULL AND TRIM(p.script_text)<>''
  AND EXISTS(SELECT 1 FROM plan_shot s WHERE s.plan_version_id=p.id)
  AND NOT EXISTS(SELECT 1 FROM plan_shot s WHERE s.plan_version_id=p.id AND NOT(s.prompt <=> p.script_text))
  AND NOT EXISTS(SELECT 1 FROM plan_shot s JOIN project_studio_asset_plan_item i ON i.shot_id=s.id WHERE s.plan_version_id=p.id);

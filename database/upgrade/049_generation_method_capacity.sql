-- REFERENCE_TO_VIDEO is an established platform method and needs 18 characters.
ALTER TABLE plan_shot MODIFY COLUMN generation_method VARCHAR(32) NOT NULL;

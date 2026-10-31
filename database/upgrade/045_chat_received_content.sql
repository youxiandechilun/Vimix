-- Keep already received public chat text through interrupted model steps and page reloads.
-- Existing protocol limits remain unchanged (at most 262144 characters per unit snapshot).
ALTER TABLE project_message MODIFY COLUMN content MEDIUMTEXT NOT NULL;

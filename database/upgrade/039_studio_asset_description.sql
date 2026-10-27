-- Single-asset description optimization shares the existing text-job snapshot and billing lifecycle.
ALTER TABLE project_studio_ai MODIFY COLUMN operation VARCHAR(32) NOT NULL;

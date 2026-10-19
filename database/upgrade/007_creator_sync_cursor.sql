-- 目录分页游标与产生游标的采集账号绑定，后续任务可继续获取历史作品。
ALTER TABLE creator_sync_job ADD COLUMN source_account_id BIGINT NULL;

-- 旧版本完成指定页数就标记 DONE；上游明确还有更多时应显示部分作品。
UPDATE creator c
JOIN creator_sync_job j ON j.id = (SELECT MAX(j2.id) FROM creator_sync_job j2 WHERE j2.creator_id = c.id)
SET c.sync_status = 'PARTIAL'
WHERE c.sync_status = 'DONE' AND j.has_more = 1;

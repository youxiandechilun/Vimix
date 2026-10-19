-- 在同一毫秒启动多个任务时，仍按稳定游标公平分配账号。
ALTER TABLE source_account_policy ADD COLUMN last_account_id BIGINT NULL;

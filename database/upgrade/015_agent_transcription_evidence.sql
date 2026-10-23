-- 每个分析单元保留实际转写结果，报告状态不依赖文字模型推测或另一任务的缓存。
ALTER TABLE agent_unit ADD COLUMN transcription_json JSON NULL;

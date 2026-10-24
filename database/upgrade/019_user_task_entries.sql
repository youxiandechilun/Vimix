-- 用户任务列表条目独立于执行任务；删除条目时不删除报告、步骤、账单或幂等历史。
CREATE TABLE user_task_entry (
  task_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  PRIMARY KEY (task_id),
  KEY idx_user_task_entry_user (user_id, task_id),
  CONSTRAINT fk_user_task_entry_task FOREIGN KEY (task_id) REFERENCES business_task (id) ON DELETE CASCADE,
  CONSTRAINT fk_user_task_entry_user FOREIGN KEY (user_id) REFERENCES user_account (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 保留升级前的列表可见范围；后续条目只能通过统一任务创建事务登记。
INSERT INTO user_task_entry (task_id, user_id)
SELECT id, user_id FROM business_task;

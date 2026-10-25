package com.vimix.workbench.service;

import com.vimix.common.web.GeneratedId;
import com.vimix.common.web.BusinessException;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.mapper.UserTaskMapper;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 任务与用户列表条目统一创建；删除列表条目不改变执行对象的生命周期。 */
@Service
public class TaskCreationService {
    private final TaskMapper tasks;
    private final UserTaskMapper entries;
    private final ProjectMapper projects;
    private final TransactionTemplate transactions;

    public TaskCreationService(TaskMapper tasks, UserTaskMapper entries, ProjectMapper projects, TransactionTemplate transactions) {
        this.tasks = tasks;
        this.entries = entries;
        this.projects = projects;
        this.transactions = transactions;
    }

    public void create(GeneratedId key, TaskRow task, Instant now) {
        transactions.executeWithoutResult(ignored -> {
            if (task.projectId() != null) {
                projects.lock(task.projectId()).filter(project -> project.userId() == task.userId())
                        .orElseThrow(BusinessException::notFound);
            }
            if (tasks.insert(key, task, now) != 1 || entries.insertEntry(task.userId(), key.value()) != 1) {
                throw new IllegalStateException("任务及列表记录创建未完成");
            }
        });
    }
}

package com.vimix.workbench.service;

import com.vimix.workbench.mapper.TaskMapper;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Single-backend account capacity adapter. Accepted videos remain active while
 * polling, including UNKNOWN results; submission-worker slots are independent.
 * A second backend JVM requires a distributed admission lock before sharing this
 * limit. This gate does not claim to reproduce the upstream server algorithm.
 */
@Component
public class StudioVideoCapacityGate {
    static final int LIMIT=50;
    static final long WAIT_MILLIS=500;
    private static final Set<String> OPEN_TASKS=Set.of("QUEUED","RUNNING","UNKNOWN");
    @FunctionalInterface interface Pause { void await(long millis) throws InterruptedException; }
    private final TaskMapper tasks;
    private final MediaTaskCompletionService completion;
    private final Pause pause;
    private static final class Gate { int references; }
    private final ConcurrentHashMap<Long,Gate> users=new ConcurrentHashMap<>();

    @Autowired
    public StudioVideoCapacityGate(TaskMapper tasks,MediaTaskCompletionService completion) {
        this(tasks,completion,Thread::sleep);
    }
    StudioVideoCapacityGate(TaskMapper tasks,MediaTaskCompletionService completion,Pause pause) {
        this.tasks=tasks;this.completion=completion;this.pause=pause;
    }

    /** No outer repeatable-read snapshot or uncommitted begin may escape the
     * account gate. completion.begin opens and commits its own transaction before
     * returning; provider I/O happens after this method has released the gate.
     */
    @Transactional(propagation=Propagation.NOT_SUPPORTED)
    public boolean begin(long userId,long taskId,long stepId,BooleanSupplier stopped) {
        Gate gate=users.compute(userId,(ignored,current)->{
            Gate retained=current==null?new Gate():current;
            retained.references++;return retained;
        });
        try {
            while(!Thread.currentThread().isInterrupted()&&!stopped.getAsBoolean()) {
                synchronized(gate) {
                    if(Thread.currentThread().isInterrupted()||stopped.getAsBoolean()||!queued(userId,taskId,stepId))return false;
                    if(tasks.countOwnedActiveVideoSteps(userId)<LIMIT)return completion.begin(taskId,stepId);
                }
                try { pause.await(WAIT_MILLIS); }
                catch(InterruptedException interrupted) { Thread.currentThread().interrupt();return false; }
            }
            return false;
        } finally {
            // Retain/release share the map's per-key serialization. A waiter keeps
            // this monitor registered until the last caller leaves it.
            users.compute(userId,(ignored,current)->--current.references==0?null:current);
        }
    }

    private boolean queued(long userId,long taskId,long stepId) {
        var task=tasks.find(taskId).orElse(null);
        return task!=null&&task.userId()==userId&&OPEN_TASKS.contains(task.status())&&tasks.steps(taskId).stream()
                .anyMatch(step->step.id()==stepId&&"VIDEO".equals(step.stepType())&&"QUEUED".equals(step.status()));
    }
}

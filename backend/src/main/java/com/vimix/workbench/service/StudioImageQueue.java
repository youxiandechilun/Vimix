package com.vimix.workbench.service;

import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.ArrayList;
import java.util.function.Consumer;

/**
 * 老马 0.1.219 zC.ot（可读 main 34617）：min(30,N) 个 worker 共享游标，
 * 单项失败不阻止本批余项。30 是本批 worker 数；这里不推断上游账号级限额。
 * 使用独立虚拟线程执行 IO，不能占用并等待承载任务本身的 jobExecutor。
 */
final class StudioImageQueue {
    private StudioImageQueue() { }

    static <T> void run(List<T> items, Consumer<T> run) {
        var next = new AtomicInteger();
        var stopped = new AtomicBoolean();
        var failures = new ConcurrentLinkedQueue<RuntimeException>();
        var pending = new ArrayList<Future<?>>();
        boolean interrupted=false;
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int index=0; index<Math.min(30,items.size()); index++) pending.add(workers.submit(() -> {
                for (int item; !stopped.get() && (item=next.getAndIncrement())<items.size();) {
                    try { run.accept(items.get(item)); }
                    catch (RuntimeException failure) { failures.add(failure); }
                }
            }));
            for (var worker:pending) try { worker.get(); }
            catch (InterruptedException failure) {
                stopped.set(true); interrupted=true; workers.shutdownNow(); break;
            } catch (ExecutionException failure) {
                failures.add(new IllegalStateException("设定图执行基础设施异常",failure.getCause()));
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("设定图批量执行已中断");
        }
        // 正常供应商失败由单项完成服务记录；只有事务/执行基础设施异常在所有在途任务结束后抛出。
        if (!failures.isEmpty()) throw failures.peek();
    }
}

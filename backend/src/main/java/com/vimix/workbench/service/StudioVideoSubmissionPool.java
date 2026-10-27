package com.vimix.workbench.service;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Original Gp submission workers: a slot ends at accepted task ID, not at
 * generation/download completion. The first submission error stops new claims;
 * already accepted tasks continue to deliver independently. */
final class StudioVideoSubmissionPool {
    @FunctionalInterface interface Work { void run(int index,Consumer<Boolean> accepted); }
    private int next;
    private boolean failed;
    private synchronized int claim(int count,BooleanSupplier stopped) {
        return failed||stopped.getAsBoolean()||next>=count?-1:next++;
    }
    private synchronized void failed() { failed=true; }
    static void run(int count,int concurrency,BooleanSupplier stopped,Work work) {
        if(count<1)return;
        var cursor=new StudioVideoSubmissionPool();
        var deliveries=java.util.Collections.synchronizedList(new ArrayList<CompletableFuture<Void>>());
        try(var threads=Executors.newVirtualThreadPerTaskExecutor()) {
            List<CompletableFuture<Void>> workers=new ArrayList<>();
            for(int worker=0;worker<Math.min(count,Math.max(1,Math.min(50,concurrency)));worker++) {
                workers.add(CompletableFuture.runAsync(()->{
                    for(int index;(index=cursor.claim(count,stopped))>=0;) {
                        final int selected=index;
                        var accepted=new CompletableFuture<Boolean>();
                        deliveries.add(CompletableFuture.runAsync(()->{
                            try { work.run(selected,accepted::complete); }
                            finally { accepted.complete(false); }
                        },threads));
                        if(!accepted.join())cursor.failed();
                    }
                },threads));
            }
            CompletableFuture.allOf(workers.toArray(CompletableFuture[]::new)).join();
            CompletableFuture.allOf(deliveries.toArray(CompletableFuture[]::new)).join();
        }
    }
}

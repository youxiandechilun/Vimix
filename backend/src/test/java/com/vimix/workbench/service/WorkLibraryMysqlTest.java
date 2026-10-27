package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.mapper.StorageMapper;
import com.vimix.asset.mapper.AssetMapper;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.CapacityService;
import com.vimix.asset.service.MediaProbe;
import com.vimix.asset.service.StorageService;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.membership.service.MembershipService;
import com.vimix.work.mapper.WorkCandidateMapper;
import com.vimix.work.mapper.WorkMapper;
import com.vimix.work.model.WorkRows.WorkRow;
import com.vimix.work.service.WorkCandidateService;
import com.vimix.work.service.WorkService;
import com.vimix.workbench.mapper.GenerationInputMapper.InputRow;
import com.vimix.workbench.model.WorkbenchRows.CandidateRow;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

/** 只用随机私有 MySQL、私有媒体目录，验证待保存目录与主动删除的真实查询和引用。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class WorkLibraryMysqlTest extends ProjectConversationMysqlFixture {
    @org.junit.jupiter.api.BeforeAll void avatarColumnForRealStorageReferenceChecks() {
        jdbc.execute("ALTER TABLE reference_comment ADD COLUMN author_avatar_object_id BIGINT NULL");
    }
    @TempDir Path directory;
    private WorkMapper works() { return mapper(WorkMapper.class); }
    private StorageMapper objects() { return mapper(StorageMapper.class); }
    private StorageService storage() {
        var properties = new VimixProperties("local", directory.toString(), 24, 24, "fixture", "fixture", "fixture",
                "http://fixture.invalid", "http://fixture.invalid", "http://fixture.invalid", null, 0);
        return new StorageService(objects(), mock(MediaProbe.class), properties, clock);
    }
    private WorkService service() {
        return new WorkService(works(), mock(MembershipService.class), mock(AssetService.class), storage(), transaction(), clock);
    }
    private WorkCandidateService pending() {
        var storage = storage();
        return new WorkCandidateService(mapper(WorkCandidateMapper.class),
                new CandidateMediaAccess(tasks, storage, service(), clock), storage, clock,
                mapper(com.vimix.workbench.mapper.CandidateUsageMapper.class));
    }
    private CandidateService candidates() {
        var storage = storage();
        return proxy(new CandidateService(tasks, projects, projectService, planService, null, null, service(), storage,
                mock(VimixProperties.class), clock, new CandidateMediaAccess(tasks, storage, service(), clock),
                mapper(com.vimix.workbench.mapper.GenerationReviewMapper.class),
                mapper(com.vimix.workbench.mapper.CandidateUsageMapper.class)), CandidateService.class);
    }

    @Test void pendingDirectoryIncludesAllDeliveredKindsButNoForeignExpiredDiscardedOrSavedResults() throws Exception {
        long owner = user(), other = user(); var p = project(owner); var foreign = project(other);
        long task = task(owner, p.id(), "GENERATE", "PARTIAL");
        var image = candidate(owner, p.id(), task, "IMAGE", "AVAILABLE", object(owner, "TEMPORARY", "image/png"), true);
        var video = candidate(owner, p.id(), task, "VIDEO", "AVAILABLE", object(owner, "TEMPORARY", "video/mp4"), true);
        candidate(owner, p.id(), task, "IMAGE", "DISCARDED", null, true);
        candidate(owner, p.id(), task, "IMAGE", "PENDING", null, true);
        candidate(owner, p.id(), task, "IMAGE", "AVAILABLE", null, false);
        candidate(owner, p.id(), task, "IMAGE", "SAVED", null, true);
        candidate(other, foreign.id(), task(other, foreign.id(), "GENERATE", "SUCCEEDED"), "IMAGE", "AVAILABLE", null, true);
        var before = tasks.candidate(owner, image.id()).orElseThrow().expiresAt();
        var list = pending().list(owner, null, null, null, 1, 1);
        assertEquals(2, list.total()); assertEquals(1, list.list().size());
        assertTrue(list.list().getFirst().canSave()); assertNotNull(list.list().getFirst().previewUrl());
        assertEquals(1, pending().list(owner, "unassigned", "IMAGE", p.title(), 1, 6).total());
        assertEquals(video.id(), pending().list(owner, null, "VIDEO", null, 1, 6).list().getFirst().id());
        assertEquals(0, pending().list(owner, "creator:99999", null, null, 1, 6).total());
        assertEquals(before, tasks.candidate(owner, image.id()).orElseThrow().expiresAt());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM final_work WHERE user_id=?", Integer.class, owner));
    }

    @Test void directoryValidatesSourceOwnershipAndExcludesAlreadySavedCandidatesWithoutMutatingThem() throws Exception {
        long owner = user(), other = user(); var p = project(owner); long task = task(owner, p.id(), "GENERATE", "SUCCEEDED");
        var invalid = candidate(owner, p.id(), task, "IMAGE", "AVAILABLE", object(other, "TEMPORARY", "image/png"), true);
        var saved = candidate(owner, p.id(), task, "IMAGE", "AVAILABLE", object(owner, "TEMPORARY", "image/png"), true);
        work(owner, p.id(), saved.id(), null, "ACTIVE", "IMAGE");
        var list = pending().list(owner, null, null, null, 1, 6);
        assertEquals(1, list.total()); assertEquals(invalid.id(), list.list().getFirst().id());
        assertFalse(list.list().getFirst().canSave()); assertNull(list.list().getFirst().previewUrl());
        assertNotNull(list.list().getFirst().unavailableReason());
        assertEquals("AVAILABLE", tasks.candidate(owner, saved.id()).orElseThrow().status());
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BusinessException.class,
                () -> pending().list(owner, null, "UNKNOWN", null, 1, 6)).code());
    }

    @Test void deleteIsOwnedIdempotentAndRetainsAssetsCandidatesAndRunningFrozenFiles() throws Exception {
        long owner = user(), other = user(); var p = project(owner);
        ObjectRow source = object(owner, "TEMPORARY", "image/png"), persistent = object(owner, "PERSISTENT", "image/png");
        long finished = task(owner, p.id(), "GENERATE", "SUCCEEDED");
        var c = candidate(owner, p.id(), finished, "IMAGE", "SAVED", source, true);
        long id = work(owner, p.id(), c.id(), persistent.id(), "ACTIVE", "IMAGE");
        long running = task(owner, p.id(), "GENERATE", "RUNNING");
        var step = new GeneratedId(); tasks.insertStep(step, running, 1, "VIDEO", null, "fixture");
        generationInputs.insert(new InputRow(step.value(), "VIDEOS", 91, "frozen", 6, 1,
                persistent.id(), "IMAGE", null, "[]", clock.instant()));
        jdbc.update("INSERT INTO asset(user_id,asset_type,name,object_id,source,created_at,updated_at) VALUES(?,'IMAGE','source',?,'UPLOAD',NOW(3),NOW(3))",
                owner, persistent.id());
        var service = service();
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class, () -> service.delete(other, id)).code());
        service.delete(owner, id); service.delete(owner, id);
        assertEquals("USER_DELETED", works().find(owner, id).orElseThrow().status());
        assertEquals(1, works().events(id).size());
        assertTrue(objects().find(persistent.id()).isPresent()); assertTrue(Files.exists(storage().path(persistent)));
        assertTrue(Files.exists(storage().path(source))); assertTrue(tasks.candidate(owner, c.id()).isPresent());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM asset WHERE object_id=?", Integer.class, persistent.id()));
        assertEquals(0, service.list(owner, false, null, null, null, "ALL", "SAVED", 1, 20).total());
        assertEquals(0, service.list(owner, true, null, null, null, "ALL", "SAVED", 1, 20).total());
        assertTrue(service.groups(owner).isEmpty());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class, () -> service.get(owner, id)).code());
        assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class, () -> service.save(new WorkService.SaveCommand(
                owner, "IMAGE", "again", null, null, "unassigned", "未归属", null, null, p.id(), c.id(), false))).code());
    }

    @Test void concurrentDeletesSerializeAndAuditOnlyOnce() throws Exception {
        long owner = user(); var p = project(owner); long id = work(owner, p.id(), null, null, "ACTIVE", "TEXT");
        var locked = new CountDownLatch(1); var release = new CountDownLatch(1); var service = service();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> transaction().executeWithoutResult(status -> {
                service.delete(owner, id); locked.countDown();
                try { assertTrue(release.await(5, TimeUnit.SECONDS)); } catch (InterruptedException e) { throw new RuntimeException(e); }
            }));
            assertTrue(locked.await(5, TimeUnit.SECONDS));
            var second = pool.submit(() -> service.delete(owner, id));
            try { assertThrows(TimeoutException.class, () -> second.get(150, TimeUnit.MILLISECONDS)); }
            finally { release.countDown(); }
            first.get(5, TimeUnit.SECONDS); second.get(5, TimeUnit.SECONDS);
        }
        assertEquals(1, works().events(id).size());
    }

    @Test void savedWorkSearchIncludesAssociatedProjectAndPaginationCountMatchesRows() {
        long owner = user(); var p = project(owner);
        work(owner, p.id(), null, null, "ACTIVE", "TEXT");
        work(owner, p.id(), null, null, "PERMANENT", "IMAGE");
        work(owner, p.id(), null, null, "RECOVERABLE", "VIDEO");
        var result = service().list(owner, false, null, null, p.title(), "ALL", "SAVED", 1, 1);
        assertEquals(2, result.total()); assertEquals(1, result.list().size());
        assertEquals(1, service().list(owner, true, null, "VIDEO", p.title(), "ALL", "SAVED", 1, 10).total());
    }

    @Test void addingWorkToAssetsPreservesWorkAndItsFileWhenAssetIsDeleted() throws Exception {
        long owner = user(); var project = project(owner); var object = object(owner, "PERSISTENT", "image/png");
        long candidateTask = task(owner, project.id(), "GENERATE", "SUCCEEDED");
        var candidate = candidate(owner, project.id(), candidateTask, "IMAGE", "SAVED", null, true);
        long workId = work(owner, project.id(), candidate.id(), object.id(), "ACTIVE", "IMAGE");
        var assetService = new AssetService(mapper(AssetMapper.class), storage(), mock(CapacityService.class), transaction(), clock);
        var workService = new WorkService(works(), mock(MembershipService.class), assetService, storage(), transaction(), clock);
        var before = workService.get(owner, workId);
        var asset = workService.moveToAssets(owner, workId);
        assertEquals(asset.id(), workService.moveToAssets(owner, workId).id());
        var after = workService.get(owner, workId);
        assertEquals("ACTIVE", after.status()); assertEquals(before.expiresAt(), after.expiresAt());
        assertEquals(1, workService.list(owner, false, null, "IMAGE", null, "ALL", "SAVED", 1, 20).total());
        assertEquals(object.id(), new CandidateMediaAccess(tasks, storage(), workService, clock).resolve(owner, candidate.id()).id());
        assetService.delete(owner, asset.id());
        assertTrue(objects().find(object.id()).isPresent()); assertTrue(Files.exists(storage().path(object)));
        assertNotNull(workService.downloadUrl(owner, workId));
        assertNotEquals(asset.id(), workService.moveToAssets(owner, workId).id());
    }

    @Test void discardRejectsOtherTasksUsingSharedFileAndThenRemainsRecoverableWithoutExtendingExpiry() throws Exception {
        long owner = user(); var original = project(owner); var next = project(owner);
        var object = object(owner, "TEMPORARY", "image/png");
        var source = candidate(owner, original.id(), task(owner, original.id(), "GENERATE", "SUCCEEDED"), "IMAGE", "AVAILABLE", object, true);
        long task = task(owner, next.id(), "GENERATE", "UNKNOWN");
        var step = new GeneratedId(); tasks.insertStep(step, task, 1, "VIDEO", null, "fixture");
        generationInputs.insert(new InputRow(step.value(), "VIDEOS", 91, "frozen", 6000, 1,
                null, "IMAGE", source.id(), "[" + object.id() + "]", clock.instant()));
        assertFalse(pending().list(owner, null, null, null, 1, 10).list().getFirst().canDiscard());
        assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class, () -> candidates().discard(owner, source.id())).code());
        assertEquals("AVAILABLE", tasks.candidate(owner, source.id()).orElseThrow().status());
        jdbc.update("UPDATE business_task SET status='SUCCEEDED' WHERE id=?", task);
        assertEquals("DISCARDED", candidates().discard(owner, source.id()).status());
        assertEquals(source.expiresAt(), tasks.candidate(owner, source.id()).orElseThrow().expiresAt());
        assertTrue(Files.exists(storage().path(object))); assertEquals(0, pending().list(owner, null, null, null, 1, 10).total());
        assertEquals("AVAILABLE", candidates().restore(owner, source.id()).status());
        assertEquals(source.expiresAt(), tasks.candidate(owner, source.id()).orElseThrow().expiresAt());
    }

    @Test void dynamicDependenciesAndAutomaticComposeHandoffProtectSharedObjects() throws Exception {
        long owner = user(); var p = project(owner); var object = object(owner, "TEMPORARY", "image/png");
        var old = candidate(owner, p.id(), task(owner, p.id(), "GENERATE", "PARTIAL"), "IMAGE", "AVAILABLE", object, true);
        long newTask = task(owner, p.id(), "GENERATE", "RUNNING");
        var sourceStep = new GeneratedId(); tasks.insertStep(sourceStep, newTask, 1, "IMAGE", null, "fixture");
        tasks.updateStep(sourceStep.value(), "SUCCEEDED", null, null, null, clock.instant());
        var cloned = candidate(owner, p.id(), newTask, "IMAGE", "AVAILABLE", object, true);
        jdbc.update("UPDATE candidate SET step_id=? WHERE id=?", sourceStep.value(), cloned.id());
        var targetStep = new GeneratedId(); tasks.insertStep(targetStep, newTask, 2, "VIDEO", null, "fixture");
        generationInputs.insert(new InputRow(targetStep.value(), "VIDEOS", 91, "frozen", 6000, 1, null, null, null,
                "[]", clock.instant(), sourceStep.value(), "GENERATED_IMAGE"));
        assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class, () -> candidates().discard(owner, old.id())).code());
        jdbc.update("UPDATE business_task SET status='SUCCEEDED' WHERE id=?", newTask);
        jdbc.update("INSERT INTO automatic_video_run(task_id,user_id,project_id,plan_version_id,mode,state,created_at,updated_at)"
                + " VALUES(?,?,?,?,'CONTINUOUS','WAITING',NOW(3),NOW(3))", newTask, owner, p.id(), p.id());
        assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class, () -> candidates().discard(owner, old.id())).code());
        jdbc.update("UPDATE automatic_video_run SET state='SUCCEEDED' WHERE task_id=?", newTask);
        assertEquals("DISCARDED", candidates().discard(owner, old.id()).status());
        assertEquals("AVAILABLE", tasks.candidate(owner, cloned.id()).orElseThrow().status());
        assertTrue(Files.exists(storage().path(object)));
    }

    @Test void discardWaitsForSubmissionAndRechecksCommittedInputFromAnotherProject() throws Exception {
        long owner = user(); var p = project(owner); var target = project(owner); var object = object(owner, "TEMPORARY", "image/png");
        var source = candidate(owner, p.id(), task(owner, p.id(), "GENERATE", "SUCCEEDED"), "IMAGE", "AVAILABLE", object, true);
        var submitted = new CountDownLatch(1); var release = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var submission = pool.submit(() -> transaction().executeWithoutResult(status -> {
                projects.lock(target.id()).orElseThrow();
                long task = task(owner, target.id(), "GENERATE", "RUNNING");
                var step = new GeneratedId(); tasks.insertStep(step, task, 1, "VIDEO", null, "fixture");
                generationInputs.insert(new InputRow(step.value(), "VIDEOS", 91, "frozen", 6000, 1,
                        object.id(), "IMAGE", source.id(), "[]", clock.instant()));
                submitted.countDown();
                try { assertTrue(release.await(5, TimeUnit.SECONDS)); } catch (InterruptedException e) { throw new RuntimeException(e); }
            }));
            assertTrue(submitted.await(5, TimeUnit.SECONDS));
            var removal = pool.submit(() -> assertThrows(BusinessException.class, () -> candidates().discard(owner, source.id())).code());
            try { assertThrows(TimeoutException.class, () -> removal.get(150, TimeUnit.MILLISECONDS)); }
            finally { release.countDown(); }
            submission.get(5, TimeUnit.SECONDS); assertEquals(ErrorCode.CONFLICT, removal.get(5, TimeUnit.SECONDS));
        }
        assertEquals("AVAILABLE", tasks.candidate(owner, source.id()).orElseThrow().status());
    }

    private CandidateRow candidate(long owner, long projectId, long task, String kind, String status,
            ObjectRow object, boolean live) {
        var key = new GeneratedId(); Instant now = clock.instant();
        tasks.insertCandidate(key, new CandidateRow(0, owner, projectId, task, null, 1, kind, "fixture result",
                object == null ? null : object.id(), null, status, false, false, now,
                now.plusSeconds(live ? 3600 : -1)));
        return tasks.candidate(owner, key.value()).orElseThrow();
    }
    private long work(long owner, long projectId, Long candidateId, Long objectId, String status, String kind) {
        var key = new GeneratedId(); Instant now = clock.instant();
        works().insert(key, new WorkRow(0, owner, kind, "saved result", objectId, "fixture text", "unassigned", "未归属",
                null, null, projectId, candidateId, now, now.plusSeconds(3600), "PERMANENT".equals(status), 30,
                now.plusSeconds(86400), null, status, null, 0, false));
        return key.value();
    }
    private ObjectRow object(long owner, String scope, String mime) throws Exception {
        String name = key(), storageKey = scope.toLowerCase() + "/" + owner + "/" + name;
        var key = new GeneratedId(); var now = clock.instant();
        objects().insert(key, new ObjectRow(0, owner, scope, name, 1, mime, storageKey, 1, 1, null, now), now);
        var row = objects().find(key.value()).orElseThrow();
        Path file = storage().path(row); Files.createDirectories(file.getParent()); Files.write(file, new byte[] { 1 });
        return row;
    }
}

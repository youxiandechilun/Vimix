package com.vimix.workbench.service;

import com.vimix.asset.controller.AssetController.AssetView;
import com.vimix.asset.model.AssetRows.AssetRow;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.AssetService.UploadSource;
import com.vimix.asset.service.CapacityService.AssetType;
import com.vimix.asset.service.StorageService;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.mapper.CreationStudioTailFrameMapper;
import com.vimix.workbench.service.media.VideoFramePreparation;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Comparator;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Local last-decoded-frame extraction. It never authorizes or calls an image/video model. */
@Service
public class CreationStudioTailFrameService {
    public record Request(long candidateId,String aspectRatio) { }
    public record Result(AssetView asset,long candidateId,String aspectRatio,boolean cached) { }
    private final ProjectService projects;
    private final CreationStudioTailFrameMapper mapper;
    private final CandidateMediaAccess candidates;
    private final StorageService storage;
    private final VideoFramePreparation frames;
    private final AssetService assets;
    private final TransactionTemplate transactions;
    private final VimixProperties properties;
    private final Clock clock;

    public CreationStudioTailFrameService(ProjectService projects,CreationStudioTailFrameMapper mapper,CandidateMediaAccess candidates,
            StorageService storage,VideoFramePreparation frames,AssetService assets,TransactionTemplate transactions,VimixProperties properties,Clock clock) {
        this.projects=projects;this.mapper=mapper;this.candidates=candidates;this.storage=storage;this.frames=frames;this.assets=assets;
        this.transactions=transactions;this.properties=properties;this.clock=clock;
    }

    public Result extract(long userId,long projectId,Request request) {
        if(request==null||request.candidateId()<1||!Set.of("9:16","16:9").contains(request.aspectRatio()==null?"":request.aspectRatio()))
            throw new BusinessException(ErrorCode.BAD_REQUEST,"请选择已生成的视频和有效画幅");
        var project=projects.get(userId,projectId);
        if(project.id()!=projectId||project.userId()!=userId||!"STUDIO".equals(project.workspace()))throw BusinessException.notFound();
        return transactions.execute(status->locked(userId,projectId,request));
    }
    private Result locked(long userId,long projectId,Request request) {
        var candidate=mapper.lockCandidate(userId,projectId,request.candidateId()).orElseThrow(BusinessException::notFound);
        if(candidate.userId()!=userId||candidate.projectId()!=projectId)throw BusinessException.notFound();
        if(candidate.isDev()||!"VIDEO".equals(candidate.kind()))throw unavailable("请选择正式生成的视频结果");
        if(!"AVAILABLE".equals(candidate.status())&&!"SAVED".equals(candidate.status()))throw unavailable("该视频结果当前不可用于尾帧续接");
        if("AVAILABLE".equals(candidate.status())&&(candidate.expiresAt()==null||!candidate.expiresAt().isAfter(clock.instant())))
            throw unavailable("视频结果已过期，请先核实原作品");
        // This shared business resolver also checks the retained work when a candidate is SAVED.
        ObjectRow source=candidates.resolve(userId,candidate.id());Path input=checkedPath(source,userId,"VIDEO");
        int planned=mapper.visibleDuration(userId,projectId,candidate.id()).filter(duration->duration>0)
                .orElseThrow(()->unavailable("原视频缺少已确认的镜头可见时长，未提取尾帧"));
        long visibleEnd=VideoFramePreparation.visibleEnd(planned,source.durationMs());
        Long cached=mapper.cachedAsset(userId,projectId,candidate.id(),request.aspectRatio(),visibleEnd).orElse(null);
        if(cached!=null) {
            try {AssetRow asset=assets.get(userId,cached);ObjectRow object=checkedAsset(asset,userId);
                return result(asset,object,request,true);
            } catch(BusinessException absent){if(absent.code()!=ErrorCode.NOT_FOUND&&absent.code()!=ErrorCode.CANDIDATE_EXPIRED)throw absent;}
        }
        Path base=properties.dataPath().resolve("temporary/studio-tail-frames").toAbsolutePath().normalize(),work=null;
        try {
            Files.createDirectories(base);work=Files.createTempDirectory(base,"tail-");
            Path frame=frames.lastFrame(input,work,"last-frame",request.aspectRatio(),visibleEnd).toAbsolutePath().normalize();
            if(!frame.startsWith(work)||!Files.isRegularFile(frame,LinkOption.NOFOLLOW_LINKS)||!frame.toRealPath().startsWith(work.toRealPath())||Files.size(frame)==0)
                throw unavailable("本机末帧未能提取，原视频保留");
            AssetRow uploaded;
            try(InputStream stream=Files.newInputStream(frame,LinkOption.NOFOLLOW_LINKS)) {
                uploaded=assets.upload(userId,AssetType.IMAGE,new UploadSource("tail-"+candidate.id()+".png",Files.size(frame),stream),"视频"+candidate.id()+"末帧");
            }
            ObjectRow object=checkedAsset(uploaded,userId);
            if(mapper.cache(userId,projectId,candidate.id(),request.aspectRatio(),visibleEnd,uploaded.id(),clock.instant())<1)
                throw new BusinessException(ErrorCode.CONFLICT,"尾帧关联未能保存，请重新核实");
            return result(uploaded,object,request,false);
        } catch(IOException failure){throw unavailable("本机末帧文件不可用，原视频保留");}
        catch(IllegalStateException failure){throw unavailable("本机末帧提取失败，原视频保留");}
        finally {if(work!=null)cleanOwnDirectory(base,work);}
    }
    private ObjectRow checkedAsset(AssetRow asset,long userId) {
        if(asset==null||asset.userId()!=userId||!"IMAGE".equals(asset.assetType())||asset.objectId()==null)throw unavailable("尾帧图片素材不可用");
        ObjectRow object=storage.object(asset.objectId());
        if(!"PERSISTENT".equals(object.scope()))throw unavailable("尾帧图片素材尚未持久保存");
        checkedPath(object,userId,"IMAGE");return object;
    }
    private Path checkedPath(ObjectRow object,long userId,String kind) {
        if(object==null||object.ownerUserId()!=userId||!kind.equals(object.kind().name())||!Set.of("PERSISTENT","TEMPORARY").contains(object.scope()))
            throw unavailable("来源媒体关联无效");
        try {
            Path root=properties.dataPath().resolve("PERSISTENT".equals(object.scope())?"persistent/objects":"temporary/candidates").toAbsolutePath().normalize();
            Path path=storage.path(object).toAbsolutePath().normalize();
            if(!path.startsWith(root)||!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)||!path.toRealPath().startsWith(root.toRealPath())
                    ||object.sizeBytes()<=0||Files.size(path)!=object.sizeBytes())throw unavailable("来源媒体文件已清理或不可用");
            return path;
        } catch(IOException|IllegalStateException invalid){throw unavailable("来源媒体文件已清理或不可用");}
    }
    private Result result(AssetRow asset,ObjectRow object,Request request,boolean cached) {
        return new Result(new AssetView(asset.id(),asset.assetType(),asset.name(),asset.description(),storage.signedUrl(object.id()),null,
                asset.source(),object.sizeBytes(),object.mimeType(),object.width(),object.height(),object.durationMs(),asset.createdAt()),request.candidateId(),request.aspectRatio(),cached);
    }
    private void cleanOwnDirectory(Path base,Path directory) {
        Path target=directory.toAbsolutePath().normalize();
        if(!target.startsWith(base)||!base.equals(target.getParent()))return;
        try(var paths=Files.walk(target)){for(Path file:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(file);}
        catch(IOException ignored){/* Only this call's random workspace is ever eligible for cleanup. */}
    }
    private static BusinessException unavailable(String message){return new BusinessException(ErrorCode.CANDIDATE_EXPIRED,message);}
}

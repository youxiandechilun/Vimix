package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.mapper.CreationStudioCandidateLinksMapper;
import com.vimix.workbench.model.CreativeStateModels.CanvasCandidate;
import com.vimix.workbench.model.CreativeStateModels.CandidateProjection;
import com.vimix.workbench.model.WorkbenchRows.CandidateRow;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read-only recovery of exact candidate identities. No generation, restore, save, or billing side effects. */
@Service
public class CreationStudioCandidateLinksService {
    public record Link(Long planVersionId,Long shotId,String kind,Long candidateId) { }
    public record Request(List<Link> items) { }
    public record Resolved(long planVersionId,long shotId,String kind,CanvasCandidate candidate,String unavailableReason) { }
    private final ProjectService projects;
    private final CreationStudioCandidateLinksMapper links;
    private final CandidateMediaAccess media;
    private final Clock clock;
    public CreationStudioCandidateLinksService(ProjectService projects,CreationStudioCandidateLinksMapper links,CandidateMediaAccess media,Clock clock){
        this.projects=projects;this.links=links;this.media=media;this.clock=clock;
    }
    @Transactional(readOnly=true)
    public List<Resolved> resolve(long userId,long projectId,Request request){
        var project=projects.get(userId,projectId);
        if(project.userId()!=userId||project.id()!=projectId||!"STUDIO".equals(project.workspace()))throw BusinessException.notFound();
        if(request==null||request.items()==null||request.items().size()>600)throw bad("候选关联数量无效，最多600项");
        var seen=new HashSet<String>();
        for(var link:request.items()){
            if(link==null||link.planVersionId()==null||link.planVersionId()<1||link.shotId()==null||link.shotId()<1
                    ||!Set.of("IMAGE","VIDEO").contains(link.kind()==null?"":link.kind())||link.candidateId()!=null&&link.candidateId()<1
                    ||!seen.add(link.planVersionId()+":"+link.shotId()+":"+link.kind()))throw bad("候选关联无效或重复");
            if(!links.ownedBinding(userId,projectId,link.planVersionId(),link.shotId()))throw BusinessException.notFound();
        }
        var result=new ArrayList<Resolved>();
        for(var link:request.items()){
            var row=links.resolve(userId,projectId,link.planVersionId(),link.shotId(),link.kind(),link.candidateId(),clock.instant());
            if(row.isEmpty()){result.add(new Resolved(link.planVersionId(),link.shotId(),link.kind(),null,"未找到该镜头的生成结果"));continue;}
            var p=row.get();
            // Validate the mapper contract too; an unrelated ID may never become a valid local association.
            if(p.userId()!=userId||p.projectId()!=projectId||!link.planVersionId().equals(p.planVersionId())||!link.shotId().equals(p.shotId())
                    ||!link.kind().equals(p.kind())||link.candidateId()!=null&&link.candidateId()!=p.id())throw BusinessException.notFound();
            var candidate=candidate(p);
            String reason=candidate.isDev()?"开发结果不能作为正式媒体":!Set.of("AVAILABLE","SAVED").contains(candidate.status())?"该生成结果已过期或不可用"
                    :candidate.previewUrl()==null||candidate.previewUrl().isBlank()?"原媒体文件不可用":null;
            result.add(new Resolved(link.planVersionId(),link.shotId(),link.kind(),candidate,reason));
        }
        return result;
    }
    private CanvasCandidate candidate(CandidateProjection p){
        var row=new CandidateRow(p.id(),p.userId(),p.projectId(),p.taskId(),p.stepId(),p.shotNo(),p.kind(),p.title(),p.objectId(),p.textContent(),p.status(),p.selectedForCompose(),p.isDev(),p.generatedAt(),p.expiresAt());
        String status="AVAILABLE".equals(p.status())&&(p.expiresAt()==null||!p.expiresAt().isAfter(clock.instant()))?"EXPIRED":p.status();
        String preview=media.previewUrl(row);var recovery=media.recovery(row);
        return new CanvasCandidate(p.id(),p.kind(),p.title(),status,p.taskStatus(),p.planVersionId(),p.shotId(),p.shotNo(),preview,"IMAGE".equals(p.kind())?preview:null,p.textContent(),p.generatedAt(),p.expiresAt(),p.selectedForCompose(),false,recovery.canRestore(),recovery.reason(),p.isDev());
    }
    private static BusinessException bad(String message){return new BusinessException(ErrorCode.BAD_REQUEST,message);}
}

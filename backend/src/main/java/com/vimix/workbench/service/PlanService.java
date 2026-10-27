package com.vimix.workbench.service;

import com.vimix.asset.service.AssetService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.workbench.mapper.PlanMapper;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.model.WorkbenchRows.PlanRow;
import com.vimix.workbench.model.WorkbenchRows.ShotAssetRow;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import com.vimix.workbench.model.VideoExecution;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 方案版本：对话修改与直接编辑都写入同一项目的新版本；已确认版本不可修改，生成中继续编辑形成新版本。
 * 修改文案／镜头时标记关联内容需更新，由用户确认重做范围。
 */
@Service
public class PlanService {

    public static final Set<String> METHODS = Set.of("TEXT_TO_IMAGE", "IMAGE_EDIT", "IMAGE_TO_VIDEO", "VIDEO_TO_VIDEO",
            "TEXT_TO_VIDEO", "REFERENCE_TO_VIDEO");

    public record ShotDraft(int durationMs, String visual, String copyText, String subtitle, String audioNote,
            String generationMethod, String prompt, String sourceRange, List<Long> assetIds, VideoExecution execution,
            Long firstFrameAssetId) {
        public ShotDraft(int durationMs,String visual,String copyText,String subtitle,String audioNote,
                String generationMethod,String prompt,String sourceRange,List<Long> assetIds,VideoExecution execution) {
            this(durationMs,visual,copyText,subtitle,audioNote,generationMethod,prompt,sourceRange,assetIds,execution,null);
        }
        public ShotDraft(int durationMs,String visual,String copyText,String subtitle,String audioNote,
                String generationMethod,String prompt,String sourceRange,List<Long> assetIds) {
            this(durationMs,visual,copyText,subtitle,audioNote,generationMethod,prompt,sourceRange,assetIds,null);
        }
    }

    public record PlanDraft(String title, String topic, String scriptText, String voicePlan, String subtitlePlan,
            String keepNotes, String changeNotes, List<ShotDraft> shots, String aspectRatio) {
        public PlanDraft(String title, String topic, String scriptText, String voicePlan, String subtitlePlan,
                String keepNotes, String changeNotes, List<ShotDraft> shots) {
            this(title, topic, scriptText, voicePlan, subtitlePlan, keepNotes, changeNotes, shots, null);
        }
    }

    public record PlanDetail(PlanRow plan, List<ShotRow> shots, Map<Long, List<Long>> shotAssets, Map<Long,Long> firstFrameAssets,
            Map<Long,com.vimix.workbench.model.CreationStudioModels.AssetPlanRow> studioAssetItems) {
        public PlanDetail(PlanRow plan,List<ShotRow> shots,Map<Long,List<Long>> shotAssets,Map<Long,Long> firstFrameAssets) {
            this(plan,shots,shotAssets,firstFrameAssets,Map.of());
        }
        public PlanDetail(PlanRow plan,List<ShotRow> shots,Map<Long,List<Long>> shotAssets) {
            this(plan,shots,shotAssets,Map.of());
        }

        public int totalDurationMs() {
            return shots.stream().mapToInt(ShotRow::durationMs).sum();
        }
    }

    private final PlanMapper mapper;
    private final ProjectService projects;
    private final AssetService assets;
    private final Clock clock;
    private final ProjectMapper projectMapper;

    public PlanService(PlanMapper mapper, ProjectService projects, AssetService assets, Clock clock, ProjectMapper projectMapper) {
        this.mapper = mapper;
        this.projects = projects;
        this.assets = assets;
        this.clock = clock;
        this.projectMapper = projectMapper;
    }

    public List<PlanRow> versions(long userId, long projectId) {
        projects.get(userId, projectId);
        return mapper.versions(projectId);
    }

    public PlanDetail detail(long userId, long planId) {
        PlanRow plan = mapper.find(planId).orElseThrow(BusinessException::notFound);
        projects.get(userId, plan.projectId());
        return detail(plan);
    }

    public PlanDetail detail(PlanRow plan) {
        List<ShotRow> shots = mapper.shots(plan.id());
        var bound = shots.isEmpty() ? List.<ShotAssetRow>of() : mapper.shotAssets(shots.stream().map(ShotRow::id).toList());
        Map<Long, List<Long>> links = bound.stream().filter(asset -> !"FIRST_FRAME".equals(asset.role()))
                        .collect(Collectors.groupingBy(ShotAssetRow::shotId,
                                Collectors.mapping(ShotAssetRow::assetId, Collectors.toList())));
        Map<Long,Long> firstFrames = bound.stream().filter(asset -> "FIRST_FRAME".equals(asset.role()))
                .collect(Collectors.toMap(ShotAssetRow::shotId,ShotAssetRow::assetId));
        var settingItems=mapper.studioAssetItems(plan.id()).stream().collect(Collectors.toMap(item->item.shotId(),item->item));
        return new PlanDetail(plan, shots, links,firstFrames,settingItems);
    }

    /**
     * 保存一个新方案版本。basedOnPlanId 不为空时比较差异，标记文案／时长改变的镜头 needsUpdate。
     * author: AGENT / USER。
     */
    @Transactional
    public PlanDetail save(long userId, long projectId, PlanDraft draft, String author, Long basedOnPlanId, boolean isDev) {
        return save(userId, projectId, draft, author, basedOnPlanId, isDev, null);
    }

    /** 单图优化要求来源仍为最新；所有保存都持有同一项目锁，比较与写入不可被其他保存穿插。 */
    @Transactional
    public PlanDetail save(long userId, long projectId, PlanDraft draft, String author, Long basedOnPlanId, boolean isDev,
            Long expectedLatestPlanId) {
        return saveDraft(userId,projectId,draft,author,basedOnPlanId,isDev,expectedLatestPlanId,"VIDEO",8000,false);
    }

    /** 创作空间人工编辑入口；只保存新版本，不调用任何生成或账务服务。 */
    @Transactional
    public PlanDetail saveStudio(long userId,long projectId,PlanDraft draft,String outputKind) {
        if(!Set.of("IMAGE","VIDEO").contains(outputKind)) throw new BusinessException(ErrorCode.BAD_REQUEST,"创作类型无效");
        return saveDraft(userId,projectId,draft,"USER",null,false,null,outputKind,50000,true);
    }

    private PlanDetail saveDraft(long userId,long projectId,PlanDraft draft,String author,Long basedOnPlanId,boolean isDev,
            Long expectedLatestPlanId,String outputKind,int maximumScriptLength,boolean studio) {
        projectMapper.lock(projectId).filter(p -> p.userId() == userId).orElseThrow(BusinessException::notFound);
        PlanRow latest = mapper.latestForUpdate(projectId).orElse(null);
        if (expectedLatestPlanId != null && (latest == null || latest.id() != expectedLatestPlanId)) {
            throw new BusinessException(ErrorCode.VERSION_CONFLICT, "方案已更新，请基于最新方案重新发起图片优化；本轮未保存旧方案");
        }
        int maximumShots=studio ? 300 : 120;
        if (draft.shots() == null || draft.shots().isEmpty() || draft.shots().size() > maximumShots) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "方案需包含1至"+maximumShots+"个镜头");
        }
        PlanRow basis = basedOnPlanId == null ? latest : mapper.find(basedOnPlanId)
                .filter(p -> p.projectId() == projectId).orElse(latest);
        String aspectRatio = draft.aspectRatio() == null || draft.aspectRatio().isBlank()
                ? basis == null ? "9:16" : basis.aspectRatio() : draft.aspectRatio();
        if (!("IMAGE".equals(outputKind) ? Set.of("1:1","9:16","16:9","2:1","3:4","4:3") : Set.of("9:16", "16:9")).contains(aspectRatio)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "IMAGE".equals(outputKind) ? "图片画幅请选择1:1、9:16、16:9、2:1、3:4或4:3" : "视频画幅请选择竖屏9:16或横屏16:9");
        }
        if (studio && draft.shots().stream().anyMatch(shot -> shot==null || shot.prompt()==null || shot.prompt().length()>20000))
            throw new BusinessException(ErrorCode.BAD_REQUEST,"分镜提示词最多20000字符，不会截断后提交");
        List<ShotRow> previous = basedOnPlanId == null ? List.of() : mapper.shots(basedOnPlanId);
        var previousBindings=previous.isEmpty() ? List.<ShotAssetRow>of() : mapper.shotAssets(previous.stream().map(ShotRow::id).toList());
        Map<Long,List<Long>> previousAssets=previousBindings.stream().filter(asset->!"FIRST_FRAME".equals(asset.role()))
                .collect(Collectors.groupingBy(ShotAssetRow::shotId,Collectors.mapping(ShotAssetRow::assetId,Collectors.toList())));
        Map<Long,Long> previousFirstFrames=previousBindings.stream().filter(asset->"FIRST_FRAME".equals(asset.role()))
                .collect(Collectors.toMap(ShotAssetRow::shotId,ShotAssetRow::assetId));
        int version = mapper.maxVersion(projectId) + 1;
        GeneratedId key = new GeneratedId();
        Instant now = clock.instant();
        mapper.insert(key, new PlanRow(0, projectId, version, "DRAFT", clip(draft.title(), 100, "未命名方案"),
                clip(draft.topic(), 300, null), clip(draft.scriptText(), maximumScriptLength, ""), clip(draft.voicePlan(), 1000, null),
                clip(draft.subtitlePlan(), 1000, null), clip(draft.keepNotes(), 1000, null),
                clip(draft.changeNotes(), 1000, null), author, isDev, now, null, outputKind, aspectRatio), now);
        if (studio) mapper.markStudio(key.value());
        int shotNo = 1;
        for (ShotDraft s : draft.shots()) {
            String method = s.generationMethod() == null ? "TEXT_TO_VIDEO" : s.generationMethod();
            if (!METHODS.contains(method)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "镜头生成方式无效");
            }
            int duration = Math.max(1000, Math.min(s.durationMs(), 60_000));
            ShotRow prior = shotNo <= previous.size() ? previous.get(shotNo - 1) : null;
            boolean changed = prior != null && (!java.util.Objects.equals(prior.copyText(), s.copyText())
                    || prior.durationMs() != duration || !java.util.Objects.equals(prior.visual(), s.visual())
                    || !java.util.Objects.equals(prior.prompt(),s.prompt()) || !java.util.Objects.equals(prior.subtitle(),s.subtitle())
                    || !java.util.Objects.equals(prior.audioNote(),s.audioNote())
                    || !java.util.Objects.equals(VideoExecution.read(prior.executionJson()),s.execution())
                    || !java.util.Objects.equals(previousFirstFrames.get(prior.id()),s.firstFrameAssetId())
                    || !java.util.Objects.equals(previousAssets.getOrDefault(prior.id(),List.of()),
                            s.assetIds()==null ? List.of() : s.assetIds()));
            GeneratedId shotKey = new GeneratedId();
            mapper.insertShot(shotKey, new ShotRow(0, key.value(), shotNo, duration, clip(s.visual(), 1000, "（未描述）"),
                    clip(s.copyText(), 1000, null), clip(s.subtitle(), 500, null), clip(s.audioNote(), 500, null), method,
                    clip(s.prompt(), studio ? 20000 : 4000, ""), clip(s.sourceRange(), 40, null), changed,
                    s.execution()==null ? null : s.execution().validate(duration,s.copyText()).json()));
            if (s.assetIds() != null) {
                List<Long> orderedAssets=s.assetIds().stream().distinct().limit(10).toList();
                for (int referenceOrder=0;referenceOrder<orderedAssets.size();referenceOrder++) {
                    Long assetId=orderedAssets.get(referenceOrder);
                    assets.get(userId, assetId);
                    mapper.insertShotAssetOrdered(shotKey.value(),assetId,"INPUT",referenceOrder);
                }
            }
            if (s.firstFrameAssetId()!=null) {
                var firstFrame=assets.get(userId,s.firstFrameAssetId());
                if (!"IMAGE".equals(firstFrame.assetType()) || s.assetIds()!=null && s.assetIds().contains(s.firstFrameAssetId()))
                    throw new BusinessException(ErrorCode.BAD_REQUEST,"首帧必须为图片，且无需重复加入参考图");
                mapper.insertShotAssetOrdered(shotKey.value(),s.firstFrameAssetId(),"FIRST_FRAME",-1);
            }
            shotNo++;
        }
        if(!studio && "VIDEO".equals(outputKind)) mapper.supersedeDrafts(projectId, key.value());
        projects.touch(projectId);
        return detail(mapper.find(key.value()).orElseThrow());
    }

    public boolean isStudio(long planId) { return mapper.isStudio(planId); }

    /** 确认用于生成：同一版本只确认一次，防止重复启动原任务。 */
    @Transactional
    public PlanRow confirm(long userId, long planId) {
        PlanRow plan = mapper.lock(planId).orElseThrow(BusinessException::notFound);
        projects.get(userId, plan.projectId());
        if ("CONFIRMED".equals(plan.status())) {
            throw new BusinessException(ErrorCode.TASK_ALREADY_SUBMITTED);
        }
        if (!"DRAFT".equals(plan.status())) {
            throw new BusinessException(ErrorCode.VERSION_CONFLICT, "该方案已被新版本替代，请基于最新版本确认");
        }
        mapper.confirm(planId, clock.instant());
        return mapper.find(planId).orElseThrow();
    }

    /** 内部读取：调用方已校验项目归属。 */
    public PlanRow planRow(long planId) {
        return mapper.find(planId).orElseThrow(BusinessException::notFound);
    }

    public PlanRow latest(long projectId) {
        return mapper.latest(projectId).orElse(null);
    }

    public boolean currentImageDesign(long planId) { return mapper.currentImageDesign(planId); }

    public ShotRow shot(long shotId) {
        return mapper.shot(shotId).orElseThrow(BusinessException::notFound);
    }

    private static String clip(String value, int max, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return value.length() > max ? value.substring(0, max) : value;
    }
}

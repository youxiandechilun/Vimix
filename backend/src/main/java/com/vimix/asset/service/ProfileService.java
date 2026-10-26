package com.vimix.asset.service;

import com.vimix.asset.mapper.AssetMapper;
import com.vimix.asset.model.AssetRows.ProfileItemRow;
import com.vimix.asset.model.AssetRows.ProfileRow;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.workbench.mapper.ProjectMapper;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 人物／商品可复用资料：关联多角度素材与事实说明；商品事实只来自用户填写，不取自参考文案。 */
@Service
public class ProfileService {

    public enum ProfileType { PERSON, PRODUCT }

    public record ProfileItem(long assetId, String angleLabel) {
    }

    public record ProfileDetail(ProfileRow profile, List<ProfileItemRow> items) {
    }

    private final AssetMapper mapper;
    private final AssetService assets;
    private final Clock clock;
    private final ProjectMapper projects;

    public ProfileService(AssetMapper mapper, AssetService assets, Clock clock, ProjectMapper projects) {
        this.mapper = mapper;
        this.assets = assets;
        this.clock = clock;
        this.projects = projects;
    }

    public List<ProfileRow> list(long userId, ProfileType type) {
        return mapper.profiles(userId, type == null ? null : type.name());
    }

    public ProfileDetail get(long userId, long id) {
        ProfileRow row = mapper.profile(userId, id).orElseThrow(BusinessException::notFound);
        return new ProfileDetail(row, mapper.profileItems(id));
    }

    /**
     * 用户全部人物／商品资料的图片素材：素材 ID → 所在资料的全部图片素材 ID（按资料内顺序，含自身）。
     * 一张图属于多份资料时合并去重。供生成时把资料多角度图作为外观参考。
     */
    public Map<Long, List<Long>> imageGroups(long userId) {
        Map<Long, List<Long>> index = new LinkedHashMap<>();
        for (ProfileRow row : mapper.profiles(userId, null)) {
            List<Long> images = mapper.profileItems(row.id()).stream().filter(i -> "IMAGE".equals(i.assetType()))
                    .map(ProfileItemRow::assetId).toList();
            for (Long id : images) {
                index.merge(id, images, (a, b) -> java.util.stream.Stream.concat(a.stream(), b.stream()).distinct().toList());
            }
        }
        return index;
    }

    @Transactional
    public ProfileDetail create(long userId, ProfileType type, String name, String description, String facts,
            List<ProfileItem> items) {
        GeneratedId key = new GeneratedId();
        mapper.insertProfile(key, userId, type.name(), requireName(name), description, facts, clock.instant());
        replaceItems(userId, key.value(), items);
        return get(userId, key.value());
    }

    @Transactional
    public ProfileDetail update(long userId, long id, String name, String description, String facts,
            List<ProfileItem> items) {
        mapper.profile(userId, id).orElseThrow(BusinessException::notFound);
        mapper.updateProfile(userId, id, requireName(name), description, facts, clock.instant());
        replaceItems(userId, id, items);
        return get(userId, id);
    }

    @Transactional
    public void delete(long userId, long id) {
        // 在第一次一致性读取前串行化本用户的选用／任务提交，防止检查后又加入资料。
        mapper.lockProfileOwnerProjects(userId);
        mapper.lockProfile(userId, id).orElseThrow(BusinessException::notFound);
        for (long projectId : mapper.profileProjectReferences(userId, id)) {
            if (projects.hasUnfinishedWork(userId, projectId)) {
                throw new BusinessException(ErrorCode.CONFLICT,
                        "这份人物／商品资料正在被创作任务使用，请等待任务结束后再删除");
            }
        }
        mapper.clearProfileSelections(userId, id);
        if (mapper.deleteProfile(userId, id) != 1) throw BusinessException.notFound();
        // FK 只清资料与素材的关联。源素材、冻结的任务对象、元素绑定及生成结果均保留。
    }

    private void replaceItems(long userId, long profileId, List<ProfileItem> items) {
        mapper.clearProfileItems(profileId);
        if (items == null) {
            return;
        }
        int sort = 0;
        for (ProfileItem item : items) {
            assets.get(userId, item.assetId());
            mapper.insertProfileItem(profileId, item.assetId(), item.angleLabel(), sort++);
        }
    }

    private static String requireName(String name) {
        if (name == null || name.isBlank() || name.trim().length() > 64) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "资料名称需为 1—64 个字符");
        }
        return name.trim();
    }
}

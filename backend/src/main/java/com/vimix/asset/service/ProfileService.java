package com.vimix.asset.service;

import com.vimix.asset.mapper.AssetMapper;
import com.vimix.asset.model.AssetRows.ProfileItemRow;
import com.vimix.asset.model.AssetRows.ProfileRow;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import java.time.Clock;
import java.util.List;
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

    public ProfileService(AssetMapper mapper, AssetService assets, Clock clock) {
        this.mapper = mapper;
        this.assets = assets;
        this.clock = clock;
    }

    public List<ProfileRow> list(long userId, ProfileType type) {
        return mapper.profiles(userId, type == null ? null : type.name());
    }

    public ProfileDetail get(long userId, long id) {
        ProfileRow row = mapper.profile(userId, id).orElseThrow(BusinessException::notFound);
        return new ProfileDetail(row, mapper.profileItems(id));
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

    public void delete(long userId, long id) {
        mapper.profile(userId, id).orElseThrow(BusinessException::notFound);
        mapper.deleteProfile(userId, id);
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

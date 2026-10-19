package com.vimix.creator.service;

import com.vimix.asset.model.StorageRows.MediaKind;
import com.vimix.asset.service.CapacityService;
import com.vimix.asset.service.StorageService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.creator.mapper.CreatorMapper;
import com.vimix.creator.mapper.ReferenceMapper;
import com.vimix.creator.model.CreatorRows.CreatorListRow;
import com.vimix.creator.model.CreatorRows.CreatorRow;
import com.vimix.creator.model.CreatorRows.TagRow;
import com.vimix.creator.model.SourceDtos.CreatorProfile;
import com.vimix.creator.model.SourceDtos.ParsedLink;
import com.vimix.creator.service.SourceClient.SourceFailure;
import com.vimix.creator.service.SourceClient.SourceSession;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 博主库：主页解析、去重添加（核容量）、标签整理与移出。添加不触发分析或扣积分。 */
@Service
public class CreatorService {

    public record Preview(String secUserId, String nickname, String signature, String avatarUrl, Long followerCount,
            Long videoCount, boolean guest, Long existingCreatorId, String homeUrl) {
    }

    private final CreatorMapper mapper;
    private final ReferenceMapper referenceMapper;
    private final SourceClient client;
    private final SourceConnectionService connections;
    private final SourceMediaService media;
    private final CapacityService capacity;
    private final CreatorSyncService syncService;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final StorageService storage;

    public CreatorService(CreatorMapper mapper, ReferenceMapper referenceMapper, SourceClient client,
            SourceConnectionService connections, SourceMediaService media, CapacityService capacity,
            CreatorSyncService syncService, TransactionTemplate transactions, Clock clock, StorageService storage) {
        this.mapper = mapper;
        this.referenceMapper = referenceMapper;
        this.client = client;
        this.connections = connections;
        this.media = media;
        this.capacity = capacity;
        this.syncService = syncService;
        this.transactions = transactions;
        this.clock = clock;
        this.storage = storage;
    }

    public List<CreatorListRow> list(long userId, String keyword, Long tagId) {
        return mapper.list(userId, keyword == null || keyword.isBlank() ? null : keyword.trim(), tagId);
    }

    public CreatorRow get(long userId, long id) {
        return mapper.find(userId, id).orElseThrow(BusinessException::notFound);
    }

    public List<String> series(long userId, long creatorId) {
        return referenceMapper.seriesNames(userId, creatorId);
    }

    public List<TagRow> tags(long userId) {
        return mapper.tags(userId);
    }

    public Preview preview(long userId, String url) {
        ParsedLink parsed = parse(url);
        SourceSession session = connections.session(userId).orElse(null);
        CreatorProfile profile;
        try {
            profile = client.profile(parsed.secUserId(), session);
        } catch (SourceFailure ex) {
            throw new BusinessException(ErrorCode.SOURCE_LINK_INVALID, ex.getMessage());
        }
        Long existing = mapper.findBySource(userId, SourceConnectionService.PLATFORM, profile.secUserId())
                .map(CreatorRow::id).orElse(null);
        String avatar = media.fetch(userId, profile.avatarUrl(), MediaKind.IMAGE, session)
                .map(obj -> storage.signedUrl(obj.id())).orElse(null);
        return new Preview(profile.secUserId(), profile.nickname(), profile.signature(), avatar,
                profile.followerCount(), profile.videoCount(), profile.guest(), existing, homeUrl(profile.secUserId()));
    }

    /** 添加博主：重复添加返回已有记录、不重复占位；超容量拒绝新增。首次目录同步在后台执行。 */
    public CreatorRow add(long userId, String url, List<String> tags, int initialPages) {
        ParsedLink parsed = parse(url);
        SourceSession session = connections.session(userId).orElse(null);
        CreatorProfile profile;
        try {
            profile = client.profile(parsed.secUserId(), session);
        } catch (SourceFailure ex) {
            throw new BusinessException(ErrorCode.SOURCE_LINK_INVALID, ex.getMessage());
        }
        var existing = mapper.findBySource(userId, SourceConnectionService.PLATFORM, profile.secUserId());
        if (existing.isPresent()) {
            return existing.get();
        }
        Instant now = clock.instant();
        Long creatorId = transactions.execute(status -> {
            capacity.requireCreatorSlot(userId);
            GeneratedId key = new GeneratedId();
            mapper.insert(key, new CreatorRow(0, userId, SourceConnectionService.PLATFORM, profile.secUserId(),
                    profile.nickname(), profile.signature(), homeUrl(profile.secUserId()), null, profile.followerCount(),
                    profile.videoCount(), null, "NEVER", null, false, now), now);
            referenceMapper.attachToCreator(userId, key.value(), SourceConnectionService.PLATFORM, profile.secUserId());
            applyTags(userId, key.value(), tags);
            return key.value();
        });
        syncService.start(userId, creatorId, initialPages);
        return get(userId, creatorId);
    }

    public CreatorRow updateTags(long userId, long id, List<String> tags, String category) {
        get(userId, id);
        transactions.executeWithoutResult(status -> {
            applyTags(userId, id, tags);
            mapper.updateCategory(userId, id, category == null || category.isBlank() ? null : category.trim());
            mapper.deleteUnusedTags(userId);
        });
        return get(userId, id);
    }

    /** 移出博主释放容量；参考视频保留来源快照（creator_id 置空），历史项目与作品不受影响。 */
    public void remove(long userId, long id) {
        get(userId, id);
        transactions.executeWithoutResult(status -> {
            mapper.delete(userId, id);
            mapper.deleteUnusedTags(userId);
        });
    }

    private void applyTags(long userId, long creatorId, List<String> tags) {
        mapper.clearTags(creatorId);
        if (tags == null) {
            return;
        }
        Set<String> names = new LinkedHashSet<>();
        for (String tag : tags) {
            if (tag != null && !tag.isBlank()) {
                names.add(tag.trim().length() > 32 ? tag.trim().substring(0, 32) : tag.trim());
            }
        }
        for (String name : names) {
            mapper.insertTag(userId, name);
            Long tagId = mapper.tagId(userId, name);
            if (tagId == null) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "用户已不存在，无法保存标签");
            }
            mapper.linkTag(creatorId, tagId);
        }
    }

    private ParsedLink parse(String url) {
        ParsedLink parsed;
        try {
            parsed = client.parse(url);
        } catch (SourceFailure ex) {
            throw new BusinessException(ErrorCode.SOURCE_LINK_INVALID, ex.getMessage());
        }
        if (!"creator".equals(parsed.kind()) || parsed.secUserId() == null) {
            throw new BusinessException(ErrorCode.SOURCE_LINK_INVALID, "这是作品链接，请到参考视频库收录或直接复刻");
        }
        return parsed;
    }

    private static String homeUrl(String secUserId) {
        return "https://www.douyin.com/user/" + secUserId;
    }
}

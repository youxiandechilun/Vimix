package com.vimix.asset.controller;

import com.vimix.asset.model.AssetRows.AssetListRow;
import com.vimix.asset.model.AssetRows.AssetReference;
import com.vimix.asset.model.AssetRows.AssetRow;
import com.vimix.asset.model.AssetRows.ProfileItemRow;
import com.vimix.asset.model.AssetRows.ProfileRow;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.AssetService.UploadSource;
import com.vimix.asset.service.CapacityService;
import com.vimix.asset.service.CapacityService.AssetType;
import com.vimix.asset.service.CapacityService.Usage;
import com.vimix.asset.service.ProfileService;
import com.vimix.asset.service.ProfileService.ProfileDetail;
import com.vimix.asset.service.ProfileService.ProfileItem;
import com.vimix.asset.service.ProfileService.ProfileType;
import com.vimix.asset.service.StorageService;
import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.common.web.PageResult;
import com.vimix.membership.model.MembershipRows.PlanVersionRow;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/assets")
public class AssetController {

    public record AssetView(long id, String assetType, String name, String description, String url, String textPreview,
            String source, Long sizeBytes, String mimeType, Integer width, Integer height, Long durationMs,
            Instant createdAt) {
    }

    public record AssetDetail(AssetView asset, String textContent, List<AssetReference> references) {
    }

    public record UploadSpec(Usage usage, PlanVersionRow plan, List<String> imageFormats, List<String> videoFormats,
            List<String> audioFormats) {
    }

    public record TextRequest(@Size(max = 120) String name, @NotBlank String content) {
    }

    public record UpdateRequest(@Size(max = 120) String name, @Size(max = 500) String description, String textContent) {
    }

    public record ProfileRequest(@NotNull ProfileType profileType, @NotBlank @Size(max = 64) String name,
            @Size(max = 1000) String description, @Size(max = 2000) String factsText, List<ProfileItem> items) {
    }

    public record ProfileItemView(long assetId, String angleLabel, String assetType, String assetName, String url) {
    }

    public record ProfileView(ProfileRow profile, List<ProfileItemView> items) {
    }

    private final AssetService assets;
    private final ProfileService profiles;
    private final CapacityService capacity;
    private final StorageService storage;

    public AssetController(AssetService assets, ProfileService profiles, CapacityService capacity, StorageService storage) {
        this.assets = assets;
        this.profiles = profiles;
        this.capacity = capacity;
        this.storage = storage;
    }

    @GetMapping
    public ApiResponse<PageResult<AssetView>> list(CurrentUser user, @RequestParam(required = false) AssetType type,
            @RequestParam(required = false) String keyword, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "30") int pageSize) {
        PageResult<AssetListRow> result = assets.list(user.userId(), type, keyword, page, pageSize);
        return ApiResponse.ok(new PageResult<>(result.list().stream().map(this::view).toList(), result.total(),
                result.page(), result.pageSize()));
    }

    @GetMapping("/spec")
    public ApiResponse<UploadSpec> spec(CurrentUser user) {
        return ApiResponse.ok(new UploadSpec(capacity.usage(user.userId()), capacity.plan(user.userId()),
                List.of("JPEG", "PNG", "WebP"), List.of("MP4", "MOV"), List.of("MP3", "WAV", "M4A")));
    }

    @PostMapping("/upload")
    public ApiResponse<AssetDetail> upload(CurrentUser user, @RequestParam AssetType type,
            @RequestParam("file") MultipartFile file, @RequestParam(required = false) String name) throws IOException {
        AssetRow row = assets.upload(user.userId(), type,
                new UploadSource(file.getOriginalFilename(), file.getSize(), file.getInputStream()), name);
        return ApiResponse.ok(detail(user.userId(), row.id()));
    }

    @PostMapping("/text")
    public ApiResponse<AssetDetail> createText(CurrentUser user, @Valid @RequestBody TextRequest request) {
        return ApiResponse.ok(detail(user.userId(), assets.createText(user.userId(), request.name(), request.content()).id()));
    }

    @GetMapping("/{id}")
    public ApiResponse<AssetDetail> get(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(detail(user.userId(), id));
    }

    @PutMapping("/{id}")
    public ApiResponse<AssetDetail> update(CurrentUser user, @PathVariable long id, @Valid @RequestBody UpdateRequest request) {
        assets.update(user.userId(), id, request.name(), request.description(), request.textContent());
        return ApiResponse.ok(detail(user.userId(), id));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(CurrentUser user, @PathVariable long id) {
        assets.delete(user.userId(), id);
        return ApiResponse.ok(null);
    }

    @GetMapping("/profiles")
    public ApiResponse<List<ProfileView>> profiles(CurrentUser user, @RequestParam(required = false) ProfileType type) {
        return ApiResponse.ok(profiles.list(user.userId(), type).stream()
                .map(p -> profileView(profiles.get(user.userId(), p.id()))).toList());
    }

    @GetMapping("/profiles/{id}")
    public ApiResponse<ProfileView> profile(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(profileView(profiles.get(user.userId(), id)));
    }

    @PostMapping("/profiles")
    public ApiResponse<ProfileView> createProfile(CurrentUser user, @Valid @RequestBody ProfileRequest r) {
        return ApiResponse.ok(profileView(profiles.create(user.userId(), r.profileType(), r.name(), r.description(),
                r.factsText(), r.items())));
    }

    @PutMapping("/profiles/{id}")
    public ApiResponse<ProfileView> updateProfile(CurrentUser user, @PathVariable long id, @Valid @RequestBody ProfileRequest r) {
        return ApiResponse.ok(profileView(profiles.update(user.userId(), id, r.name(), r.description(), r.factsText(),
                r.items())));
    }

    @DeleteMapping("/profiles/{id}")
    public ApiResponse<Void> deleteProfile(CurrentUser user, @PathVariable long id) {
        profiles.delete(user.userId(), id);
        return ApiResponse.ok(null);
    }

    private AssetDetail detail(long userId, long id) {
        AssetRow row = assets.get(userId, id);
        AssetListRow listRow = assets.byIds(userId, List.of(id)).getFirst();
        return new AssetDetail(view(listRow), row.textContent(), assets.references(userId, id));
    }

    private AssetView view(AssetListRow a) {
        return new AssetView(a.id(), a.assetType(), a.name(), a.description(), storage.signedUrl(a.objectId()),
                a.textPreview(), a.source(), a.sizeBytes(), a.mimeType(), a.width(), a.height(), a.durationMs(),
                a.createdAt());
    }

    private ProfileView profileView(ProfileDetail d) {
        List<ProfileItemView> items = d.items().stream().map((ProfileItemRow i) -> new ProfileItemView(i.assetId(),
                i.angleLabel(), i.assetType(), i.assetName(), storage.signedUrl(i.objectId()))).toList();
        return new ProfileView(d.profile(), items);
    }
}

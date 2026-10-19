package com.vimix.creator.service;

import com.vimix.common.auth.CredentialCipher;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.creator.mapper.SourceAccountMapper;
import com.vimix.creator.mapper.SourceAccountMapper.Account;
import com.vimix.creator.mapper.SourceAccountMapper.Policy;
import com.vimix.creator.service.SourceClient.SourceSession;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 用户自己的账号池：按任务选择会话，分页固定账号；遇到风控不换号重放。 */
@Service
public class SourceConnectionService {
    public static final String PLATFORM = "douyin";
    public record AccountView(long id, String label, String status, boolean enabled, Instant connectedAt,
            Instant verifiedAt, Instant lastUsedAt, String lastError, String verificationUrl) {}
    public record PolicyView(String strategy, Long preferredAccountId, Instant pausedUntil) {}
    public record AccountPool(List<AccountView> accounts, PolicyView policy, long availableCount) {}
    public record ConnectionStatus(String status, Instant connectedAt, Instant verifiedAt, long accountCount, long availableCount) {}

    private final SourceAccountMapper mapper;
    private final CredentialCipher cipher;
    private final Clock clock;

    public SourceConnectionService(SourceAccountMapper mapper, CredentialCipher cipher, Clock clock) {
        this.mapper=mapper; this.cipher=cipher; this.clock=clock;
    }

    public AccountPool accounts(long userId) {
        var rows=mapper.list(userId);
        var p=mapper.policy(userId).orElse(new Policy(userId,"ROUND_ROBIN",null,null,clock.instant(),null));
        return new AccountPool(rows.stream().map(this::view).toList(),
                new PolicyView(p.strategy(),p.preferredAccountId(),p.pausedUntil()),rows.stream().filter(this::available).count());
    }
    public AccountView account(long userId,long id) { return view(require(userId,id)); }
    private Account require(long userId,long id) { return mapper.find(userId,id).orElseThrow(BusinessException::notFound); }
    private boolean available(Account a) { return a.enabled() && "CONNECTED".equals(a.status()) && !a.credentialCipher().isBlank(); }
    private AccountView view(Account a) {
        String url=a.verificationUrlCipher()==null ? null : cipher.decrypt(a.verificationUrlCipher());
        return new AccountView(a.id(),a.accountLabel(),a.status(),a.enabled(),a.createdAt(),a.verifiedAt(),a.lastUsedAt(),a.lastError(),officialVerificationUrl(url));
    }
    public ConnectionStatus status(long userId) {
        var pool=accounts(userId);
        var first=pool.accounts().stream().filter(a -> a.enabled() && "CONNECTED".equals(a.status())).findFirst();
        String state=pool.availableCount()>0 ? "CONNECTED" : pool.accounts().isEmpty() ? "NONE" : "NEEDS_RELOGIN";
        return new ConnectionStatus(state,first.map(AccountView::connectedAt).orElse(null),first.map(AccountView::verifiedAt).orElse(null),pool.accounts().size(),pool.availableCount());
    }

    @Transactional
    public AccountView create(long userId,String text) {
        mapper.ensurePolicy(userId,clock.instant()); mapper.lockPolicy(userId);
        if(mapper.list(userId).size()>=20) throw new BusinessException(ErrorCode.BAD_REQUEST,"最多添加 20 个抖音账号");
        GeneratedId key=new GeneratedId();
        mapper.insert(key,userId,label(text),clock.instant());
        return account(userId,key.value());
    }
    public AccountView edit(long userId,long id,String text,boolean enabled) {
        require(userId,id); mapper.edit(userId,id,label(text),enabled); return account(userId,id);
    }
    @Transactional
    public AccountView saveSession(long userId,long id,String cookie,String userAgent) {
        require(userId,id);
        String sid=cookieValue(cookie,"sessionid");
        if(sid==null) sid=cookieValue(cookie,"sessionid_ss");
        if(cookie==null || cookie.length()>16000 || cookie.contains("\r") || cookie.contains("\n") || sid==null || sid.isBlank())
            throw new BusinessException(ErrorCode.BAD_REQUEST,"未取得抖音登录会话，请在官方窗口完成登录");
        String identity=cookieValue(cookie,"uid_tt");
        String hash=hash(identity==null ? sid : identity);
        var existing=mapper.findIdentity(userId,hash);
        if(existing.isPresent() && existing.get().id()!=id)
            throw new BusinessException(ErrorCode.CONFLICT,"这个抖音账号已在列表中，请使用原账号的“重新登录”入口");
        mapper.connect(userId,id,cipher.encrypt(cookie),userAgent==null ? null : userAgent.substring(0,Math.min(userAgent.length(),300)),hash,clock.instant());
        return account(userId,id);
    }
    /** 兼容旧客户端，保留已连接的其他账号。 */
    @Transactional
    public ConnectionStatus connect(long userId,String cookie,String userAgent) {
        String identity=cookieValue(cookie,"uid_tt"), sid=cookieValue(cookie,"sessionid");
        if(sid==null) sid=cookieValue(cookie,"sessionid_ss");
        if(sid==null) throw new BusinessException(ErrorCode.BAD_REQUEST,"未取得抖音登录会话");
        var existing=mapper.findIdentity(userId,hash(identity==null ? sid : identity));
        long id=existing.isPresent() ? existing.get().id() : create(userId,"抖音账号").id();
        saveSession(userId,id,cookie,userAgent);
        return status(userId);
    }
    @Transactional
    public PolicyView policy(long userId,String strategy,Long preferred) {
        if(!List.of("ROUND_ROBIN","FIXED").contains(strategy)) throw new BusinessException(ErrorCode.BAD_REQUEST,"采集方式无效");
        if("FIXED".equals(strategy)) {
            if(preferred==null) throw new BusinessException(ErrorCode.BAD_REQUEST,"请选择固定采集账号");
            require(userId,preferred);
        } else preferred=null;
        mapper.ensurePolicy(userId,clock.instant());
        mapper.updatePolicy(userId,strategy,preferred,clock.instant());
        return accounts(userId).policy();
    }
    @Transactional
    public Optional<SourceSession> session(long userId) {
        mapper.ensurePolicy(userId,clock.instant());
        Policy policy=mapper.lockPolicy(userId);
        if(policy.pausedUntil()!=null && policy.pausedUntil().isAfter(clock.instant()))
            throw new BusinessException(ErrorCode.SOURCE_UNAVAILABLE,"抖音请求频繁，采集已暂缓；稍后可重试，请查看账号管理");
        var accounts=mapper.list(userId);
        var candidates=accounts.stream().filter(this::available)
                .filter(a -> !"FIXED".equals(policy.strategy()) || java.util.Objects.equals(policy.preferredAccountId(),a.id()))
                .sorted(Comparator.comparingLong(Account::id)).toList();
        if(candidates.isEmpty()) {
            boolean blocked=accounts.stream().anyMatch(a -> a.enabled() && !"PENDING".equals(a.status()));
            if(blocked || "FIXED".equals(policy.strategy()))
                throw new BusinessException(ErrorCode.SOURCE_UNAVAILABLE,"没有可用的抖音账号，请到账号管理完成验证或重新登录");
            return Optional.empty();
        }
        Account selected="ROUND_ROBIN".equals(policy.strategy()) && policy.lastAccountId()!=null
                ? candidates.stream().filter(a -> a.id()>policy.lastAccountId()).findFirst().orElse(candidates.get(0)) : candidates.get(0);
        mapper.used(userId,selected.id(),clock.instant());
        mapper.selected(userId,selected.id());
        return Optional.of(decrypt(selected));
    }
    public SourceSession accountSession(long userId,long id) {
        Account a=require(userId,id);
        if(a.credentialCipher().isBlank()) throw new BusinessException(ErrorCode.BAD_REQUEST,"请先登录这个抖音账号");
        return decrypt(a);
    }
    private SourceSession decrypt(Account a) { return new SourceSession(cipher.decrypt(a.credentialCipher()),a.userAgent(),a.userId(),a.id()); }
    public void requireUsable(SourceSession session) {
        if(session==null || session.accountId()==null) return;
        Account current=require(session.userId(),session.accountId());
        if(!available(current) || !cipher.decrypt(current.credentialCipher()).equals(session.cookie()))
            throw new SourceClient.SourceFailure("ACCOUNT_PAUSED","当前采集账号已暂停，请在账号管理中处理",false);
    }
    public void verified(long userId,long id) { require(userId,id); mapper.verified(userId,id,clock.instant()); }
    public void verification(long userId,long id,String url) {
        require(userId,id); String official=officialVerificationUrl(url);
        if(official==null) throw new BusinessException(ErrorCode.BAD_REQUEST,"仅支持抖音官方验证链接");
        mapper.state(userId,id,"NEEDS_VERIFY","请在官方页面完成安全或身份验证",cipher.encrypt(official));
    }
    public void recordFailure(SourceSession session,String code,String message,String verificationUrl) {
        if(session==null || session.accountId()==null) return;
        var current=mapper.find(session.userId(),session.accountId());
        if(current.isEmpty() || !cipher.decrypt(current.get().credentialCipher()).equals(session.cookie())) return;
        String state=switch(code) {
            case "LOGIN_REQUIRED" -> "NEEDS_RELOGIN";
            case "VERIFICATION_REQUIRED" -> "NEEDS_VERIFY";
            case "RATE_LIMITED" -> "COOLDOWN";
            default -> null;
        };
        if(state==null) return;
        String url=officialVerificationUrl(verificationUrl);
        String safeMessage=switch(state) {
            case "NEEDS_RELOGIN" -> "登录会话已过期，请重新登录";
            case "NEEDS_VERIFY" -> "抖音要求安全或身份验证，请在官方页面完成";
            default -> "请求频繁，账号已暂停；稍后检查登录后再使用";
        };
        mapper.state(session.userId(),session.accountId(),state,safeMessage,url==null ? null : cipher.encrypt(url));
        if("COOLDOWN".equals(state)) mapper.pause(session.userId(),clock.instant().plusSeconds(60),clock.instant());
    }
    @Transactional
    public void revoke(long userId,long id) {
        require(userId,id); mapper.revoke(userId,id,clock.instant());
        mapper.policy(userId).filter(p -> java.util.Objects.equals(p.preferredAccountId(),id))
                .ifPresent(p -> mapper.updatePolicy(userId,"ROUND_ROBIN",null,clock.instant()));
    }
    public void revoke(long userId) { mapper.list(userId).forEach(a -> revoke(userId,a.id())); }
    public void markNeedsRelogin(long userId) { mapper.list(userId).forEach(a -> mapper.state(userId,a.id(),"NEEDS_RELOGIN","请重新登录",null)); }

    public static String officialVerificationUrl(String value) {
        if(value==null || value.length()>4000) return null;
        try {
            URI uri=URI.create(value); String host=uri.getHost();
            if(!"https".equalsIgnoreCase(uri.getScheme()) || host==null || uri.getUserInfo()!=null || (uri.getPort()!=-1 && uri.getPort()!=443)) return null;
            host=host.toLowerCase(java.util.Locale.ROOT);
            for(String domain:List.of("douyin.com","bytedance.com","byteacct.com","snssdk.com","zijieapi.com"))
                if(host.equals(domain) || host.endsWith("."+domain)) return value;
        } catch(IllegalArgumentException ignored) {}
        return null;
    }
    private static String label(String text) { return text==null || text.isBlank() ? "抖音账号" : text.trim().substring(0,Math.min(text.trim().length(),64)); }
    private static String cookieValue(String cookie,String name) {
        if(cookie==null) return null;
        for(String part:cookie.split(";")) { String[] pair=part.trim().split("=",2); if(pair.length==2 && name.equals(pair[0]) && !pair[1].isBlank()) return pair[1]; }
        return null;
    }
    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch(java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
}

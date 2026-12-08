package com.gccloud.gcpaas.dataroom.core.agent;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gccloud.gcpaas.dataroom.core.constant.DataRoomRole;
import com.gccloud.gcpaas.dataroom.core.constant.UserStatus;
import com.gccloud.gcpaas.dataroom.core.entity.McpTokenEntity;
import com.gccloud.gcpaas.dataroom.core.entity.UserEntity;
import com.gccloud.gcpaas.dataroom.core.exception.DataRoomException;
import com.gccloud.gcpaas.dataroom.core.mapper.McpTokenMapper;
import com.gccloud.gcpaas.dataroom.core.mapper.UserMapper;
import com.gccloud.gcpaas.dataroom.core.page.service.PageShareService;
import com.gccloud.gcpaas.dataroom.core.shiro.LoginUser;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Date;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/** Issues an internal MCP credential for each authenticated local Agent caller. */
@Service
@Slf4j
public class InternalMcpTokenService {
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final String OWNER_SEPARATOR = "::user::";
    @Resource private McpTokenMapper mcpTokenMapper;
    @Resource private UserMapper userMapper;

    private final Map<String, CachedToken> tokensByUserId = new ConcurrentHashMap<>();
    private String tokenName;

    /**
     * Revoke credentials from earlier processes, including the former shared-account token.
     * A failure aborts Agent initialization instead of retaining a shared administrator identity.
     */
    public synchronized void initialize(String configuredName) {
        if (StringUtils.isBlank(configuredName)) {
            throw new IllegalArgumentException("智能体内部令牌名称不能为空");
        }
        tokenName = configuredName;
        // Filter literal names again: SQL LIKE treats '_' and '%' in a configured prefix as wildcards.
        var previous = mcpTokenMapper.selectList(new LambdaQueryWrapper<McpTokenEntity>()
                .and(q -> q.eq(McpTokenEntity::getName, configuredName)
                        .or().likeRight(McpTokenEntity::getName, configuredName + OWNER_SEPARATOR)));
        previous.stream().filter(row -> configuredName.equals(row.getName())
                || row.getName().startsWith(configuredName + OWNER_SEPARATOR))
                .forEach(row -> mcpTokenMapper.deleteById(row.getId()));
        tokensByUserId.clear();
    }

    /** Only the request thread's verified Shiro principal may establish a caller identity. */
    public CallerIdentity captureCaller(LoginUser principal) {
        if (principal == null || StringUtils.isBlank(principal.getId())
                || (principal.getExtProps() != null
                && Boolean.TRUE.equals(principal.getExtProps().get(PageShareService.SHARE_EXT_FLAG)))) {
            throw denied();
        }
        CallerIdentity identity = new CallerIdentity(principal.getId(), principal.getAccount(), principal.getTenantCode());
        requireCaller(identity);
        return identity;
    }

    /** Recheck the captured identity after crossing the AG-UI executor boundary. */
    public UserEntity requireCaller(CallerIdentity identity) {
        if (identity == null) throw denied();
        UserEntity user = requireDeveloperUser(identity.userId());
        if (!Objects.equals(identity.account(), user.getAccount())
                || !Objects.equals(identity.tenantCode(), user.getTenantCode())) {
            throw denied();
        }
        return user;
    }

    public UserEntity requireDeveloperUser(String userId) {
        if (StringUtils.isBlank(userId)) throw denied();
        UserEntity user = userMapper.selectById(userId);
        if (user == null || !Objects.equals(userId, user.getId()) || !"0".equals(user.getDelFlag())
                || user.getStatus() != UserStatus.NORMAL || StringUtils.isBlank(user.getAccount())
                || (user.getExpireDate() != null && !user.getExpireDate().after(new Date()))
                || user.getRoleCodeList().stream().map(String::trim).noneMatch(role ->
                        DataRoomRole.DEVELOPER.equals(role) || DataRoomRole.MANAGER.equals(role))) {
            throw denied();
        }
        return user;
    }

    /** Plaintext stays in memory; MCP authentication reloads the owner and current roles per call. */
    public synchronized String getOrCreateToken(String userId) {
        UserEntity user = requireDeveloperUser(userId);
        if (tokenName == null) throw new IllegalStateException("智能体令牌服务尚未初始化");
        CachedToken cached = tokensByUserId.get(userId);
        if (cached != null && Objects.equals(cached.tenantCode(), user.getTenantCode())) {
            McpTokenEntity row = mcpTokenMapper.selectById(cached.id());
            if (row != null && "0".equals(row.getDelFlag()) && Objects.equals(row.getUserId(), userId)
                    && Objects.equals(row.getTenantCode(), user.getTenantCode())
                    && Objects.equals(row.getTokenHash(), hash(cached.rawToken()))
                    && row.getExpireTime() != null && row.getExpireTime().after(new Date())) {
                return cached.rawToken();
            }
        }
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        String raw = "drmcp_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        // Replace this user's internal credential only; personal/external-client tokens remain valid.
        String ownedName = tokenName + OWNER_SEPARATOR + userId;
        mcpTokenMapper.delete(new LambdaQueryWrapper<McpTokenEntity>()
                .eq(McpTokenEntity::getName, ownedName).eq(McpTokenEntity::getUserId, userId));
        McpTokenEntity row = new McpTokenEntity();
        row.setName(ownedName);
        row.setUserId(userId);
        row.setTenantCode(user.getTenantCode());
        row.setTokenHash(hash(raw));
        row.setTokenPrefix(raw.substring(0, 14));
        row.setExpireTime(Date.from(Instant.now().plus(100 * 365L, ChronoUnit.DAYS)));
        row.setCreateDate(new Date());
        if (mcpTokenMapper.insert(row) != 1) {
            throw new DataRoomException("当前用户的智能体凭据初始化失败", 503);
        }
        tokensByUserId.put(userId, new CachedToken(row.getId(), raw, user.getTenantCode()));
        return raw;
    }

    private static String hash(String raw) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            log.error("SHA-256 unavailable", e);
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static DataRoomException denied() {
        return new DataRoomException("仅有效的本地开发者或管理员可使用智能体", 403);
    }

    public record CallerIdentity(String userId, String account, String tenantCode) {}
    private record CachedToken(String id, String rawToken, String tenantCode) {}
}

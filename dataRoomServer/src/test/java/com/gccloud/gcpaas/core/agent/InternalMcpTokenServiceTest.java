package com.gccloud.gcpaas.core.agent;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.gccloud.gcpaas.dataroom.core.agent.InternalMcpTokenService;
import com.gccloud.gcpaas.dataroom.core.constant.UserStatus;
import com.gccloud.gcpaas.dataroom.core.entity.McpTokenEntity;
import com.gccloud.gcpaas.dataroom.core.entity.UserEntity;
import com.gccloud.gcpaas.dataroom.core.exception.DataRoomException;
import com.gccloud.gcpaas.dataroom.core.mapper.McpTokenMapper;
import com.gccloud.gcpaas.dataroom.core.mapper.UserMapper;
import com.gccloud.gcpaas.dataroom.core.mcp.service.McpTokenService;
import com.gccloud.gcpaas.dataroom.core.page.service.PageShareService;
import com.gccloud.gcpaas.dataroom.core.shiro.LoginUser;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.logging.nologging.NoLoggingImpl;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Date;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class InternalMcpTokenServiceTest {
    private SqlSession session;
    private McpTokenMapper tokenMapper;
    private UserMapper userMapper;
    private InternalMcpTokenService internal;
    private McpTokenService authenticator;
    private UserEntity alice;
    private UserEntity bob;

    @BeforeEach
    void setUp() throws Exception {
        UnpooledDataSource dataSource = new UnpooledDataSource("org.h2.Driver",
                "jdbc:h2:mem:agent_identity_" + UUID.randomUUID(), "sa", "");
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.setLogImpl(NoLoggingImpl.class);
        configuration.setEnvironment(new Environment("test", new JdbcTransactionFactory(), dataSource));
        configuration.addMapper(McpTokenMapper.class);
        session = new MybatisSqlSessionFactoryBuilder().build(configuration).openSession(true);
        Path upgrade = Path.of("../doc/sql/dataroom_mcp_token.upgrade.sql");
        if (!Files.exists(upgrade)) upgrade = Path.of("doc/sql/dataroom_mcp_token.upgrade.sql");
        new ResourceDatabasePopulator(new FileSystemResource(upgrade)).populate(session.getConnection());
        tokenMapper = session.getMapper(McpTokenMapper.class);
        userMapper = mock(UserMapper.class);
        alice = user("alice-id", "alice", "developer");
        bob = user("bob-id", "bob", "manager");
        when(userMapper.selectById(anyString())).thenAnswer(invocation -> switch ((String) invocation.getArgument(0)) {
            case "alice-id" -> alice;
            case "bob-id" -> bob;
            default -> null;
        });
        internal = new InternalMcpTokenService();
        ReflectionTestUtils.setField(internal, "mcpTokenMapper", tokenMapper);
        ReflectionTestUtils.setField(internal, "userMapper", userMapper);
        authenticator = new McpTokenService();
        ReflectionTestUtils.setField(authenticator, "mcpTokenMapper", tokenMapper);
        ReflectionTestUtils.setField(authenticator, "userMapper", userMapper);
        internal.initialize("agent-internal");
    }

    @AfterEach
    void tearDown() {
        if (session != null) session.close();
    }

    @Test
    void distinctUserIdsReceiveIndependentCredentialsAndCacheNeverUsesAccount() {
        String aliceToken = internal.getOrCreateToken(alice.getId());
        String bobToken = internal.getOrCreateToken(bob.getId());
        assertNotEquals(aliceToken, bobToken);
        assertEquals(aliceToken, internal.getOrCreateToken(alice.getId()));
        assertEquals("alice-id", authenticator.authenticate(aliceToken).getId());
        assertEquals("bob-id", authenticator.authenticate(bobToken).getId());
        assertEquals("developer", authenticator.authenticate(aliceToken).getRole());
        assertEquals("manager", authenticator.authenticate(bobToken).getRole());
        assertEquals(2, tokenMapper.selectList(null).size());
        assertTrue(tokenMapper.selectList(null).stream().allMatch(row ->
                !row.getTokenHash().equals(aliceToken) && !row.getTokenHash().equals(bobToken)));
    }

    @Test
    void restartRevokesFormerSharedAndPerUserCredentialsButPreservesPersonalToken() {
        McpTokenEntity legacy = token("agent-internal", bob.getId());
        McpTokenEntity personal = token("personal-agent", alice.getId());
        tokenMapper.insert(legacy);
        tokenMapper.insert(personal);
        String previous = internal.getOrCreateToken(alice.getId());
        internal.initialize("agent-internal");
        assertNull(tokenMapper.selectById(legacy.getId()));
        assertNotNull(tokenMapper.selectById(personal.getId()));
        assertThrows(DataRoomException.class, () -> authenticator.authenticate(previous));
        String current = internal.getOrCreateToken(alice.getId());
        assertNotEquals(previous, current);
        assertEquals("alice-id", authenticator.authenticate(current).getId());
    }

    @Test
    void everyUseRechecksLiveStatusRoleExpiryAndTenant() {
        String raw = internal.getOrCreateToken(alice.getId());
        var identity = internal.captureCaller(principal(alice));
        alice.setStatus(UserStatus.LOCKED);
        assertThrows(DataRoomException.class, () -> internal.requireCaller(identity));
        assertThrows(DataRoomException.class, () -> authenticator.authenticate(raw));
        alice.setStatus(UserStatus.NORMAL);
        alice.setRole("sharer");
        assertThrows(DataRoomException.class, () -> internal.getOrCreateToken(alice.getId()));
        // The MCP principal also changes immediately, so the existing Agent cannot retain its old role.
        assertEquals("sharer", authenticator.authenticate(raw).getRole());
        alice.setRole("developer");
        alice.setExpireDate(new Date(0));
        assertThrows(DataRoomException.class, () -> internal.requireCaller(identity));
        alice.setExpireDate(null);
        alice.setTenantCode("another-tenant");
        assertThrows(DataRoomException.class, () -> internal.requireCaller(identity));
        assertThrows(DataRoomException.class, () -> authenticator.authenticate(raw));
    }

    @Test
    void callerMustMatchTrustedLocalPrincipalAndShareIdentityCannotAcquireDeveloperToken() {
        LoginUser valid = principal(alice);
        assertEquals(alice.getId(), internal.captureCaller(valid).userId());
        valid.setAccount("forged-account");
        assertThrows(DataRoomException.class, () -> internal.captureCaller(valid));
        LoginUser share = principal(bob);
        share.setExtProps(Map.of(PageShareService.SHARE_EXT_FLAG, true));
        assertThrows(DataRoomException.class, () -> internal.captureCaller(share));
        assertThrows(DataRoomException.class, () -> internal.captureCaller(null));
        assertThrows(DataRoomException.class, () -> internal.requireDeveloperUser("missing"));
    }

    private static UserEntity user(String id, String account, String role) {
        UserEntity user = new UserEntity();
        user.setId(id); user.setAccount(account); user.setRole(role); user.setDelFlag("0");
        user.setTenantCode("tenant-a"); user.setStatus(UserStatus.NORMAL);
        return user;
    }

    private static LoginUser principal(UserEntity user) {
        LoginUser principal = new LoginUser();
        BeanUtils.copyProperties(user, principal);
        return principal;
    }

    private static McpTokenEntity token(String name, String userId) {
        McpTokenEntity row = new McpTokenEntity();
        row.setName(name); row.setUserId(userId); row.setTenantCode("tenant-a");
        row.setTokenHash(UUID.randomUUID().toString()); row.setTokenPrefix("test-prefix");
        row.setExpireTime(new Date(System.currentTimeMillis() + 60_000));
        row.setCreateDate(new Date());
        return row;
    }
}

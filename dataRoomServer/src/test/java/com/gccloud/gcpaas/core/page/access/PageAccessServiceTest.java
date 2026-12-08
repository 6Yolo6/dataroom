package com.gccloud.gcpaas.core.page.access;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gccloud.gcpaas.dataroom.core.constant.PageStatus;
import com.gccloud.gcpaas.dataroom.core.constant.PageType;
import com.gccloud.gcpaas.dataroom.core.constant.UserStatus;
import com.gccloud.gcpaas.dataroom.core.entity.PageAclEntity;
import com.gccloud.gcpaas.dataroom.core.entity.PageEntity;
import com.gccloud.gcpaas.dataroom.core.entity.UserEntity;
import com.gccloud.gcpaas.dataroom.core.exception.DataRoomException;
import com.gccloud.gcpaas.dataroom.core.mapper.PageAclMapper;
import com.gccloud.gcpaas.dataroom.core.mapper.PageMapper;
import com.gccloud.gcpaas.dataroom.core.mapper.UserMapper;
import com.gccloud.gcpaas.dataroom.core.page.access.PageAccessService;
import com.gccloud.gcpaas.dataroom.core.page.access.PageAccessService.Action;
import com.gccloud.gcpaas.dataroom.core.page.access.dto.PageAccessGrantDto;
import com.gccloud.gcpaas.dataroom.core.page.access.dto.PageAccessSaveDto;
import com.gccloud.gcpaas.dataroom.core.page.service.PageShareService;
import com.gccloud.gcpaas.dataroom.core.shiro.LoginUser;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.logging.nologging.NoLoggingImpl;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.util.ThreadContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PageAccessServiceTest {

    private PageAccessService service;
    private PageMapper pageMapper;
    private PageAclMapper aclMapper;
    private UserMapper userMapper;
    private SqlSession session;
    private LoginUser principal;
    private PageEntity page;

    @BeforeEach
    void setUp() throws Exception {
        UnpooledDataSource dataSource = new UnpooledDataSource("org.h2.Driver",
                "jdbc:h2:mem:page_acl_" + UUID.randomUUID(), "sa", "");
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.setLogImpl(NoLoggingImpl.class);
        configuration.setEnvironment(new Environment("test", new JdbcTransactionFactory(), dataSource));
        configuration.addMapper(PageMapper.class);
        configuration.addMapper(PageAclMapper.class);
        configuration.addMapper(UserMapper.class);
        session = new MybatisSqlSessionFactoryBuilder().build(configuration).openSession(true);
        new ResourceDatabasePopulator(new FileSystemResource(h2Path())).populate(session.getConnection());
        pageMapper = session.getMapper(PageMapper.class);
        aclMapper = session.getMapper(PageAclMapper.class);
        userMapper = session.getMapper(UserMapper.class);
        service = new PageAccessService();
        ReflectionTestUtils.setField(service, "pageMapper", pageMapper);
        ReflectionTestUtils.setField(service, "pageAclMapper", aclMapper);
        ReflectionTestUtils.setField(service, "userMapper", userMapper);
        principal = loginUser(user("user-1", "alice", "developer"));
        userMapper.insert(principal);
        Subject subject = mock(Subject.class);
        when(subject.getPrincipal()).thenAnswer(invocation -> principal);
        ThreadContext.bind(subject);
        page = new PageEntity();
        page.setId("page-id");
        page.setCode("page_1");
        page.setName("Test page");
        page.setCreateUser("alice");
        page.setPageStatus(PageStatus.PUBLISHED);
        pageMapper.insert(page);
    }

    @AfterEach
    void tearDown() {
        ThreadContext.unbindSubject();
        if (session != null) session.close();
    }

    @Test
    void legacyCreatorAccountDoesNotImplicitlyGrantAnyPermission() {
        assertFalse(service.allowed(page, Action.VIEW));
        assertFalse(service.allowed(page, Action.EDIT));
        assertEquals(403, assertThrows(DataRoomException.class,
                () -> service.require("page_1", Action.VIEW)).getCode());
        assertTrue(aclMapper.getByPageCode("page_1").isEmpty());
    }

    @Test
    void managerHasAllActionsWithoutStoredGrantsAndInheritsDeveloper() {
        principal.setRole("manager");
        assertTrue(service.isManager());
        assertTrue(service.isDeveloper());
        assertTrue(service.permissions(page).manage());
        for (Action action : Action.values()) assertTrue(service.allowed(page, action));
    }

    @Test
    void userIdSurvivesAccountRenameAndCannotBeReusedByAnotherAccount() {
        acl("USER", "user-1", Action.VIEW);
        principal.setAccount("renamed");
        assertTrue(service.allowed(page, Action.VIEW));
        principal.setId("different-user");
        principal.setAccount("alice");
        assertFalse(service.allowed(page, Action.VIEW));
    }

    @Test
    void developerInheritsSharerGrantsAndCombinesRoleAndUserActions() {
        acl("ROLE", "sharer", Action.VIEW);
        acl("USER", "user-1", Action.EDIT, Action.SHARE);
        assertTrue(service.allowed(page, Action.VIEW));
        assertTrue(service.allowed(page, Action.EDIT));
        assertTrue(service.allowed(page, Action.SHARE));
        assertFalse(service.allowed(page, Action.PUBLISH));
        assertFalse(service.permissions(page).manage());
        assertFalse(service.isManager());
        assertTrue(service.isDeveloper());
    }

    @Test
    void demotingUserToSharerImmediatelyCapsAllExistingGrantsAtView() {
        acl("USER", "user-1", Action.values());
        principal.setRole("sharer");
        assertTrue(service.allowed(page, Action.VIEW));
        for (Action action : List.of(Action.EDIT, Action.PUBLISH, Action.DELETE, Action.SHARE)) {
            assertFalse(service.allowed(page, action));
        }
        assertFalse(service.isDeveloper());
    }

    @Test
    void viewOnlyReadsPublishedStageAndCannotReadPreviewDesignHistoryOrSnapshot() {
        acl("USER", "user-1", Action.VIEW);
        assertDoesNotThrow(() -> service.requireRead("page_1", PageStatus.PUBLISHED));
        for (PageStatus status : List.of(PageStatus.DESIGN, PageStatus.PREVIEW,
                PageStatus.HISTORY, PageStatus.SNAPSHOT)) {
            assertEquals(403, assertThrows(DataRoomException.class,
                    () -> service.requireRead("page_1", status)).getCode());
        }
        assertThrows(DataRoomException.class, () -> service.requireRead("page_1", null));
    }

    @Test
    void publishedReadRequiresCurrentPublishedStateEvenForManager() {
        principal.setRole("manager");
        page.setPageStatus(PageStatus.DESIGN);
        pageMapper.updateById(page);
        assertEquals(404, assertThrows(DataRoomException.class,
                () -> service.requireRead("page_1", PageStatus.PUBLISHED)).getCode());
        assertDoesNotThrow(() -> service.requireRead("page_1", PageStatus.DESIGN));
        assertDoesNotThrow(() -> service.requireRead("page_1", PageStatus.PREVIEW));
    }

    @Test
    void editGrantDoesNotImplyPublishedViewOrHistoryRead() {
        acl("USER", "user-1", Action.EDIT);
        assertDoesNotThrow(() -> service.requireRead("page_1", PageStatus.PREVIEW));
        assertThrows(DataRoomException.class, () -> service.requireRead("page_1", PageStatus.PUBLISHED));
        assertThrows(DataRoomException.class, () -> service.requireRead("page_1", PageStatus.HISTORY));
    }

    @Test
    void sharePrincipalIgnoresAllAclAndManagerRoleAndReadsOnlyItsPublishedPage() {
        acl("ROLE", "sharer", Action.VIEW);
        principal.setRole("manager");
        principal.setExtProps(Map.of(PageShareService.SHARE_EXT_FLAG, true,
                PageShareService.SHARE_EXT_PAGE_CODE, "page_1"));
        assertFalse(service.isManager());
        assertFalse(service.isDeveloper());
        for (Action action : Action.values()) assertFalse(service.allowed(page, action));
        assertDoesNotThrow(() -> service.requireRead("page_1", PageStatus.PUBLISHED));
        assertThrows(DataRoomException.class, () -> service.requireRead("page_1", PageStatus.DESIGN));
        principal.setExtProps(Map.of(PageShareService.SHARE_EXT_FLAG, true,
                PageShareService.SHARE_EXT_PAGE_CODE, "other-page"));
        assertThrows(DataRoomException.class, () -> service.requireRead("page_1", PageStatus.PUBLISHED));
        assertThrows(DataRoomException.class, () -> service.detail("page_1"));
    }

    @Test
    void creatorGrantUsesCurrentUserIdAndDeletePhysicallyRevokesIt() {
        service.grantCreator("page_1");
        PageAclEntity grant = aclMapper.getByPageCode("page_1").get(0);
        assertEquals("USER", grant.getSubjectType());
        assertEquals("user-1", grant.getSubjectId());
        for (Action action : Action.values()) assertTrue(service.allowed(page, action));
        service.deleteByPageCode("page_1");
        assertTrue(aclMapper.getByPageCode("page_1").isEmpty());
        assertFalse(service.allowed(page, Action.VIEW));
    }

    @Test
    void onlyManagerMayReadReplaceOrSearchGrantsAndSharerCannotGrantCreator() {
        assertThrows(DataRoomException.class, () -> service.detail("page_1"));
        assertThrows(DataRoomException.class, () -> service.save(dto(grant("USER", "user-1", "VIEW"))));
        assertThrows(DataRoomException.class, () -> service.users("alice"));
        principal.setRole("sharer");
        assertThrows(DataRoomException.class, () -> service.grantCreator("page_1"));
    }

    @Test
    void managerReplacementCanRevokeAllGrants() {
        acl("USER", "user-1", Action.EDIT);
        principal.setRole("manager");
        service.save(dto(grant("ROLE", "sharer", "VIEW")));
        assertEquals(1, aclMapper.getByPageCode("page_1").size());
        assertEquals("ROLE", service.detail("page_1").getGrants().get(0).getSubjectType());
        assertEquals(List.of("VIEW"), service.detail("page_1").getGrants().get(0).getPermissions());
        service.save(dto());
        assertTrue(aclMapper.getByPageCode("page_1").isEmpty());
    }

    @Test
    void invalidGrantListNeverDeletesPreviousGrants() {
        acl("USER", "user-1", Action.VIEW);
        principal.setRole("manager");
        for (PageAccessSaveDto invalid : List.of(
                dto(grant("ROLE", "unknown", "VIEW")),
                dto(grant("USER", "missing", "VIEW")),
                dto(grant("ACCOUNT", "alice", "VIEW")),
                dto(grant(null, "user-1", "VIEW")),
                dto(grant("USER", "user-1", "INVALID")),
                dto(grant("USER", "user-1", "VIEW", "VIEW")),
                dto(grant("USER", "user-1")),
                dto(grant("USER", "user-1", "VIEW"), grant("USER", "user-1", "EDIT")))) {
            assertEquals(400, assertThrows(DataRoomException.class, () -> service.save(invalid)).getCode());
            assertEquals(1, aclMapper.getByPageCode("page_1").size());
            assertTrue(aclMapper.getByPageCode("page_1").get(0).getCanView());
        }
    }

    @Test
    void managerCannotGrantDeveloperActionsToSharerRoleOrSharerUser() {
        userMapper.insert(user("viewer-1", "viewer", "sharer"));
        principal.setRole("manager");
        assertThrows(DataRoomException.class, () -> service.save(dto(grant("ROLE", "sharer", "EDIT"))));
        assertThrows(DataRoomException.class, () -> service.save(dto(grant("USER", "viewer-1", "DELETE"))));
        assertDoesNotThrow(() -> service.save(dto(grant("USER", "viewer-1", "VIEW"))));
    }

    @Test
    void deletedUserCannotReceiveGrantsAndDeletedPageCannotBeRead() {
        UserEntity deleted = user("deleted-user", "deleted", "developer");
        userMapper.insert(deleted);
        userMapper.deleteById(deleted.getId());
        principal.setRole("manager");
        assertThrows(DataRoomException.class,
                () -> service.save(dto(grant("USER", deleted.getId(), "VIEW"))));
        pageMapper.deleteById(page.getId());
        assertEquals(404, assertThrows(DataRoomException.class, () -> service.requirePage("page_1")).getCode());
    }

    @Test
    void directoriesSupportViewEditDeleteButNeverPublishOrShare() {
        page.setPageType(PageType.DIRECTORY);
        // page_type is immutable in the production mapper, so persist a new directory.
        pageMapper.deleteById(page.getId());
        page.setId("directory-id");
        page.setCode("directory_1");
        pageMapper.insert(page);
        principal.setRole("manager");
        assertTrue(service.allowed(page, Action.EDIT));
        assertFalse(service.allowed(page, Action.PUBLISH));
        assertFalse(service.allowed(page, Action.SHARE));
        PageAccessSaveDto invalid = dto(grant("ROLE", "developer", "PUBLISH"));
        invalid.setPageCode("directory_1");
        assertThrows(DataRoomException.class, () -> service.save(invalid));
        service.grantCreator("directory_1");
        PageAclEntity stored = aclMapper.getByPageCode("directory_1").get(0);
        assertTrue(stored.getCanView());
        assertTrue(stored.getCanEdit());
        assertTrue(stored.getCanDelete());
        assertFalse(stored.getCanPublish());
        assertFalse(stored.getCanShare());
        assertThrows(DataRoomException.class, () -> service.requireRead("directory_1", PageStatus.PUBLISHED));
    }

    @Test
    void usersAreBoundedFilteredAndExcludePasswordAndDeletedAccounts() throws Exception {
        principal.setRole("manager");
        for (int index = 0; index < 105; index++) {
            userMapper.insert(user("user-list-" + index, "list-" + index, "sharer"));
        }
        UserEntity deleted = user("user-deleted", "list-deleted", "sharer");
        userMapper.insert(deleted);
        userMapper.deleteById(deleted.getId());
        List<PageAccessService.AccessUserView> users = service.users("list-");
        assertEquals(100, users.size());
        assertTrue(users.stream().noneMatch(user -> user.id().equals("user-deleted")));
        assertEquals(1, service.users("alice").size());
        assertEquals(4, new ObjectMapper().readTree(new ObjectMapper().writeValueAsString(users.get(0))).size());
        assertFalse(new ObjectMapper().writeValueAsString(users).contains("password"));
    }

    @Test
    void missingPrincipalCannotReadOrManageAndInvalidPageCodeIsRejected() {
        principal = null;
        assertFalse(service.allowed(page, Action.VIEW));
        assertEquals(401, assertThrows(DataRoomException.class,
                () -> service.requireRead("page_1", PageStatus.PUBLISHED)).getCode());
        assertEquals(401, assertThrows(DataRoomException.class, () -> service.users(null)).getCode());
        assertEquals(400, assertThrows(DataRoomException.class, () -> service.requirePage(" ")).getCode());
    }

    private void acl(String type, String id, Action... actions) {
        PageAclEntity grant = new PageAclEntity();
        grant.setPageCode(page.getCode());
        grant.setSubjectType(type);
        grant.setSubjectId(id);
        List<Action> requested = Arrays.asList(actions);
        grant.setCanView(requested.contains(Action.VIEW));
        grant.setCanEdit(requested.contains(Action.EDIT));
        grant.setCanPublish(requested.contains(Action.PUBLISH));
        grant.setCanDelete(requested.contains(Action.DELETE));
        grant.setCanShare(requested.contains(Action.SHARE));
        aclMapper.insert(grant);
    }

    private PageAccessGrantDto grant(String type, String id, String... actions) {
        PageAccessGrantDto grant = new PageAccessGrantDto();
        grant.setSubjectType(type);
        grant.setSubjectId(id);
        grant.setPermissions(Arrays.asList(actions));
        return grant;
    }

    private PageAccessSaveDto dto(PageAccessGrantDto... grants) {
        PageAccessSaveDto dto = new PageAccessSaveDto();
        dto.setPageCode("page_1");
        dto.setGrants(Arrays.asList(grants));
        return dto;
    }

    private UserEntity user(String id, String account, String role) {
        UserEntity user = new UserEntity();
        user.setId(id);
        user.setAccount(account);
        user.setUsername(account);
        user.setPassword("unused-test-value");
        user.setRole(role);
        user.setStatus(UserStatus.NORMAL);
        return user;
    }

    private LoginUser loginUser(UserEntity user) {
        LoginUser loginUser = new LoginUser();
        BeanUtils.copyProperties(user, loginUser);
        return loginUser;
    }

    private Path h2Path() {
        for (String candidate : List.of("src/main/resources/h2/dataroom_h2.all.sql",
                "dataRoomServer/src/main/resources/h2/dataroom_h2.all.sql")) {
            if (Files.exists(Path.of(candidate))) return Path.of(candidate);
        }
        throw new IllegalStateException("H2 schema not found");
    }
}

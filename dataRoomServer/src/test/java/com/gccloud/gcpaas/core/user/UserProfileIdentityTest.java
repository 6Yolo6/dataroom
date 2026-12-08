package com.gccloud.gcpaas.core.user;

import com.gccloud.gcpaas.dataroom.core.constant.DataRoomRole;
import com.gccloud.gcpaas.dataroom.core.exception.DataRoomException;
import com.gccloud.gcpaas.dataroom.core.page.service.PageShareService;
import com.gccloud.gcpaas.dataroom.core.shiro.LoginUser;
import com.gccloud.gcpaas.dataroom.core.user.UserController;
import com.gccloud.gcpaas.dataroom.core.user.dto.UserProfileDTO;
import com.gccloud.gcpaas.dataroom.core.user.service.UserService;
import org.apache.shiro.authz.annotation.RequiresRoles;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.util.ThreadContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UserProfileIdentityTest {

    private final UserService users = mock(UserService.class);
    private final UserController controller = new UserController();
    private LoginUser principal;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(controller, "userService", users);
        principal = new LoginUser();
        principal.setId("local-user-id");
        principal.setAccount("signed-in-account");
        principal.setRole(DataRoomRole.SHARER);
        Subject subject = mock(Subject.class);
        when(subject.getPrincipal()).thenAnswer(invocation -> principal);
        ThreadContext.bind(subject);
    }

    @AfterEach
    void tearDown() {
        ThreadContext.unbindSubject();
    }

    @Test
    void ordinaryViewerCanUpdateOnlyTheirAuthenticatedAccount() throws Exception {
        assertEquals(200, controller.updateProfile(dto()).getCode());

        verify(users).updateProfile("signed-in-account", "Updated name", null);
        verifyNoMoreInteractions(users);
        RequiresRoles roles = UserController.class.getMethod("updateProfile", UserProfileDTO.class)
                .getAnnotation(RequiresRoles.class);
        assertArrayEquals(new String[]{DataRoomRole.SHARER}, roles.value());
    }

    @Test
    void shareIdentityIsRejectedEvenIfItHasAnIdAccountAndManagerRole() {
        principal.setRole(DataRoomRole.MANAGER);
        principal.setExtProps(Map.of(PageShareService.SHARE_EXT_FLAG, true,
                PageShareService.SHARE_EXT_PAGE_CODE, "shared-page"));

        assertEquals(403, assertThrows(DataRoomException.class,
                () -> controller.updateProfile(dto())).getCode());
        verifyNoInteractions(users);
    }

    @Test
    void missingImmutableUserIdCannotUseAnAccountNameToUpdateProfile() {
        principal.setId(null);

        assertEquals(403, assertThrows(DataRoomException.class,
                () -> controller.updateProfile(dto())).getCode());
        verifyNoInteractions(users);
    }

    @Test
    void missingAuthenticatedAccountCannotUpdateProfile() {
        principal.setAccount(" ");

        assertEquals(403, assertThrows(DataRoomException.class,
                () -> controller.updateProfile(dto())).getCode());
        verifyNoInteractions(users);
    }

    @Test
    void missingPrincipalCannotUpdateProfile() {
        principal = null;

        assertEquals(403, assertThrows(DataRoomException.class,
                () -> controller.updateProfile(dto())).getCode());
        verifyNoInteractions(users);
    }

    private UserProfileDTO dto() {
        UserProfileDTO dto = new UserProfileDTO();
        dto.setUsername("Updated name");
        return dto;
    }
}

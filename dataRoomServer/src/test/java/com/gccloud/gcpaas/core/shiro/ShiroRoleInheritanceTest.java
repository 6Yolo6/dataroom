package com.gccloud.gcpaas.core.shiro;

import com.gccloud.gcpaas.dataroom.core.constant.DataRoomRole;
import com.gccloud.gcpaas.dataroom.core.shiro.LoginUser;
import com.gccloud.gcpaas.dataroom.core.shiro.ShiroAuthRealm;
import org.apache.shiro.authz.AuthorizationInfo;
import org.apache.shiro.subject.SimplePrincipalCollection;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ShiroRoleInheritanceTest {

    private final ExposedRealm realm = new ExposedRealm();

    @Test
    void singleManagerRoleCanUseDeveloperAndViewerEndpoints() {
        LoginUser user = user(DataRoomRole.MANAGER);

        assertEquals(Set.of("manager", "developer", "sharer"), realm.authorization(user).getRoles());
        assertTrue(realm.hasRole(principals(user), DataRoomRole.MANAGER));
        assertTrue(realm.hasRole(principals(user), DataRoomRole.DEVELOPER));
        assertTrue(realm.hasRole(principals(user), DataRoomRole.SHARER));
        assertEquals(DataRoomRole.MANAGER, user.getRole(), "Authorization must not modify the stored coarse role");
    }

    @Test
    void singleDeveloperRoleCanViewButCannotManage() {
        LoginUser user = user(DataRoomRole.DEVELOPER);

        assertEquals(Set.of("developer", "sharer"), realm.authorization(user).getRoles());
        assertTrue(realm.hasRole(principals(user), DataRoomRole.DEVELOPER));
        assertTrue(realm.hasRole(principals(user), DataRoomRole.SHARER));
        assertFalse(realm.hasRole(principals(user), DataRoomRole.MANAGER));
        assertEquals(DataRoomRole.DEVELOPER, user.getRole());
    }

    @Test
    void sharerCannotAcquireDeveloperOrManagerRole() {
        LoginUser user = user(DataRoomRole.SHARER);

        assertEquals(Set.of("sharer"), realm.authorization(user).getRoles());
        assertTrue(realm.hasRole(principals(user), DataRoomRole.SHARER));
        assertFalse(realm.hasRole(principals(user), DataRoomRole.DEVELOPER));
        assertFalse(realm.hasRole(principals(user), DataRoomRole.MANAGER));
    }

    @Test
    void whitespaceAndDuplicateRoleEntriesKeepTheSameHierarchy() {
        assertEquals(Set.of("manager", "developer", "sharer"),
                realm.authorization(user(" manager, developer ,manager,sharer ")).getRoles());
    }

    @Test
    void missingOrUnrecognizedRoleDoesNotGainAnyBuiltInRole() {
        for (String role : new String[]{null, "", "unknown"}) {
            LoginUser user = user(role);
            for (String required : Set.of("manager", "developer", "sharer")) {
                assertFalse(realm.hasRole(principals(user), required));
            }
        }
    }

    private LoginUser user(String role) {
        LoginUser user = new LoginUser();
        user.setId("role-test-user");
        user.setAccount("role-test-account");
        user.setRole(role);
        return user;
    }

    private SimplePrincipalCollection principals(LoginUser user) {
        return new SimplePrincipalCollection(user, realm.getName());
    }

    private static class ExposedRealm extends ShiroAuthRealm {
        AuthorizationInfo authorization(LoginUser user) {
            return doGetAuthorizationInfo(new SimplePrincipalCollection(user, getName()));
        }
    }
}

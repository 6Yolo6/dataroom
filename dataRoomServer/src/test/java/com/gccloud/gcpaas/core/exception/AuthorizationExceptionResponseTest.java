package com.gccloud.gcpaas.core.exception;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gccloud.gcpaas.dataroom.core.exception.DataRoomExceptionHandler;
import org.apache.shiro.authz.AuthorizationException;
import org.apache.shiro.authz.UnauthorizedException;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AuthorizationExceptionResponseTest {

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new DeniedController())
            .setControllerAdvice(new DataRoomExceptionHandler()).build();
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void authorizationFailureReturnsBusiness403WithOnlyTheContextRelativeInterface() throws Exception {
        String body = mvc.perform(get("/test-context/dataRoom/test/authorization")
                        .contextPath("/test-context"))
                .andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);

        assertDenial(body, "/dataRoom/test/authorization");
    }

    @Test
    void unauthorizedFailureReturnsBusiness403WithoutRequiredRoleDetails() throws Exception {
        String body = mvc.perform(get("/test-context/dataRoom/test/unauthorized")
                        .contextPath("/test-context"))
                .andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);

        assertDenial(body, "/dataRoom/test/unauthorized");
    }

    private void assertDenial(String body, String path) throws Exception {
        JsonNode response = json.readTree(body);
        assertEquals(403, response.get("code").intValue());
        assertEquals("您无权限访问 " + path + " 接口", response.get("message").textValue());
        assertFalse(body.contains("manager"));
        assertFalse(body.contains("private_permission"));
        assertFalse(body.contains("/test-context"));
    }

    @RestController
    static class DeniedController {

        @GetMapping("/dataRoom/test/authorization")
        public void authorization() {
            throw new AuthorizationException("Requires role [manager] and private_permission");
        }

        @GetMapping("/dataRoom/test/unauthorized")
        public void unauthorized() {
            throw new UnauthorizedException("Requires role [manager] and private_permission");
        }
    }
}

package com.gccloud.gcpaas.dataroom.lab;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.gccloud.gcpaas.dataroom.core.config.DataRoomConfig;
import com.gccloud.gcpaas.dataroom.core.constant.UserStatus;
import com.gccloud.gcpaas.dataroom.core.entity.UserEntity;
import com.gccloud.gcpaas.dataroom.core.user.service.TokenService;
import com.gccloud.gcpaas.dataroom.core.user.service.UserService;
import com.gccloud.gcpaas.dataroom.core.util.RsaUtils;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** Local test fixtures only. No authentication endpoints or security overrides. */
@Component
@Profile("labfixtures")
public class LabFixtures implements ApplicationRunner {
    private final UserService users;
    private final TokenService tokens;
    private final DataRoomConfig config;
    private final Environment environment;
    public LabFixtures(UserService users, TokenService tokens, DataRoomConfig config, Environment environment) {
        this.users = users; this.tokens = tokens; this.config = config; this.environment = environment;
    }
    @Override
    public void run(ApplicationArguments args) throws Exception {
        Path input = Path.of(environment.getRequiredProperty("lab.fixture-path"));
        JSONObject fixtures = JSON.parseObject(Files.readString(input, StandardCharsets.UTF_8));
        JSONArray accounts = fixtures.getJSONArray("accounts");
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < accounts.size(); i++) {
            JSONObject item = accounts.getJSONObject(i);
            String account = item.getString("account");
            UserEntity user = users.getByAccount(account);
            if (user == null) {
                user = new UserEntity();
                user.setAccount(account);
                user.setUsername(item.getString("username"));
                user.setRole(item.getString("role"));
                user.setPassword(RsaUtils.encryptByPublicKey(item.getString("password"), config.getPublicKey()));
                user.setStatus(UserStatus.NORMAL);
                user.setLoginFailCount(0);
                users.save(user);
            }
            result.put(account, Map.of("token", tokens.createToken(account), "roles", user.getRole()));
        }
        Path output = Path.of(environment.getRequiredProperty("lab.token-path"));
        Files.writeString(output, JSON.toJSONString(result), StandardCharsets.UTF_8);
        System.out.println("LAB_FIXTURES_READY accounts=" + accounts.size());
    }
}

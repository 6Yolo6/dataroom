package com.gccloud.gcpaas.dataroom.core.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gccloud.gcpaas.dataroom.core.agent.responses.ResponsesModel;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.model.Model;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionMode;
import io.agentscope.extensions.model.dashscope.DashScopeChatModel;
import io.agentscope.extensions.model.dashscope.formatter.DashScopeChatFormatter;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import io.agentscope.extensions.model.openai.formatter.OpenAIChatFormatter;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.tools.McpServerConfig;
import io.agentscope.harness.agent.tools.ToolsConfig;
import io.agentscope.spring.boot.agui.common.AguiAgentRegistryCustomizer;
import io.agentscope.spring.boot.agui.common.AguiProperties;
import io.agentscope.spring.boot.agui.common.ThreadSessionManager;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 对话式大屏设计 Agent 配置。
 *
 * <p>通过 AG-UI Spring Boot Starter 暴露 SSE 端点（/dataRoom/agui/run），
 * Agent 使用 HarnessAgent，工作区为固定目录（默认 ./agentWorkspace）：
 * 启动时从 classpath 的 agent-workspace/ 种子目录补齐 AGENTS.md 与 skills/，
 * MCP 默认接入本系统暴露的 dataroom-mcp-server（代码写死），
 * 并合并固定目录下 tools.json 中额外声明的 MCP 服务。
 */
@Slf4j
@Configuration
@ConditionalOnProperty(prefix = "dataroom.agent", name = "enabled", havingValue = "true", matchIfMissing = true)
public class DataRoomAgentConfiguration {

    /**
     * 内置 AG-UI 代理 ID
     */
    public static final String AGENT_ID = "dataroom-designer";

    /**
     * classpath 种子目录中的固定文件清单（新增种子文件时需同步维护）
     */
    private static final String[] SEED_FILES = {
            "AGENTS.md",
            "skills/page-designer/SKILL.md",
            "skills/dataset/SKILL.md",
    };

    /**
     * Agent 基础系统提示词的 classpath 资源路径，位于 system prompt 首位（harness 其余内容由中间件追加在其后）。
     * 内容独立于 Java 代码维护，调整提示词只需修改该文件。
     */
    private static final String SYS_PROMPT_RESOURCE = "agent-workspace/SysPrompt.md";

    /**
     * 工作区内的系统提示词覆盖文件名。有意不列入 SEED_FILES：避免"补齐不覆盖"策略导致种子更新不同步，
     * 仅当用户在工作区显式创建该文件时才作为覆盖通道（Agent 实例按会话创建，新会话生效）。
     */
    private static final String SYS_PROMPT_OVERRIDE_FILE = "SysPrompt.md";

    /**
     * classpath 默认系统提示词，启动时加载；资源缺失或读取失败时为 null（等价于不设置 sysPrompt）。
     */
    private volatile String defaultSystemPrompt;

    private static final ObjectMapper MAPPER = new ObjectMapper().registerModule(new JavaTimeModule());

    @Resource
    private AgentProperties agentProperties;
    @Resource
    private ModelSourceService modelSourceService;
    @Resource
    private InternalMcpTokenService internalMcpTokenService;
    @Resource
    private Environment environment;

    private Path workspacePath;
    @PostConstruct
    public void init() {
        workspacePath = Path.of(agentProperties.getWorkspaceDir()).toAbsolutePath().normalize();
        seedWorkspace();
        defaultSystemPrompt = loadClasspathSystemPrompt();
        internalMcpTokenService.initialize(agentProperties.getInternalTokenName());
    }

    @org.springframework.context.annotation.Bean
    public ThreadSessionManager dataRoomThreadSessionManager(AguiProperties properties) {
        if (!properties.isServerSideMemory()) {
            throw new IllegalStateException("智能体用户身份隔离要求 agentscope.agui.server-side-memory=true");
        }
        return new UserBoundAguiSessionManager(properties.getMaxThreadSessions(), properties.getSessionTimeoutMinutes(),
                internalMcpTokenService, this::createAgentForUser);
    }

    /**
     * 注册 AG-UI 代理工厂。server-side-memory 开启时，同一线程（threadId）复用同一 Agent 实例。
     */
    @org.springframework.context.annotation.Bean
    public AguiAgentRegistryCustomizer dataRoomAguiAgentRegistryCustomizer() {
        return registry -> {
            // The session manager receives the authenticated userId explicitly. A plain Supplier
            // has no caller context, so direct/global factory lookup must fail closed.
            registry.registerFactory(AGENT_ID, DataRoomAgentConfiguration::rejectUnboundFactory);
            Runnable register = () -> modelSourceService.sourceIds().forEach(id ->
                    registry.registerFactory(AGENT_ID + "--" + id, DataRoomAgentConfiguration::rejectUnboundFactory));
            register.run();
            modelSourceService.setChangeListener(register);
        };
    }

    private static Agent rejectUnboundFactory() {
        throw new IllegalStateException("创建智能体需要已验证的用户会话");
    }

    private Agent createAgentForUser(String userId, String requestedAgentId) {
        internalMcpTokenService.requireDeveloperUser(userId);
        if (requestedAgentId != null && requestedAgentId.startsWith(AGENT_ID + "--")) {
            String sourceId = requestedAgentId.substring((AGENT_ID + "--").length());
            return createAgent(modelSourceService.resolve(sourceId), sourceId, userId);
        }
        if (!AGENT_ID.equals(requestedAgentId)) {
            throw new IllegalArgumentException("未知的智能体标识");
        }
        if (modelSourceService != null && modelSourceService.hasDefault()) {
            String id = modelSourceService.defaultSourceId();
            return createAgent(modelSourceService.resolve(id), id, userId);
        }
        return createAgent(agentProperties.getModel(), null, userId);
    }

    private Agent createAgent(AgentProperties.Model modelConfig, String sourceId, String userId) {
        Model configuredModel = buildModel(modelConfig);
        if (sourceId != null) configuredModel = new SourceBoundModel(sourceId, modelSourceService, configuredModel);
        HarnessAgent.Builder builder = HarnessAgent.builder()
                .name(AGENT_ID)
                .agentId(AGENT_ID)
                .sysPrompt(resolveSystemPrompt())
                .model(configuredModel)
                .workspace(workspacePath)
                .maxIters(modelConfig.getMaxIters())
                // 安全边界：禁止任意命令执行与网页访问，Agent 只能通过 MCP 工具操作系统
                .disableShellTool()
                .disableWebTools()
                // 禁用子代理委派（agent_spawn/wait_async_results 等工具随之移除）：
                // 异步子代理的实际耗时常超过 wait_async_results 的硬编码等待预算（2×120s），
                // 主 Agent 等待预算耗尽后会被迫提前结束 AG-UI 运行，前端停止按钮消失、
                // 而子代理仍在后台构建页面，其完成结果也不会再推送给用户。
                // 每个任务的工作由该任务的主 Agent 在单次运行内同步完成；不同 threadId 可独立并行，
                // 保证运行状态与真实进度一致、全部工具调用对用户可见。
                .disableSubagents()
                // 工具面已收敛到 MCP 与平台工具，默认权限模式下所有工具调用都会挂起等待审批，
                // 对话场景无人值守，直接放行（BYPASS）
                .permissionContext(PermissionContextState.builder().mode(PermissionMode.BYPASS).build());
        ToolsConfig toolsConfig = buildToolsConfig(userId);
        if (toolsConfig != null) {
            builder.toolsConfig(toolsConfig);
        }
        return builder.build();
    }

    private Model buildModel(AgentProperties.Model modelConfig) {
        if (StringUtils.isBlank(modelConfig.getApiKey())) {
            log.warn("dataroom.agent.model.api-key 未配置，Agent 调用模型将失败，请在环境变量中配置对应密钥");
        }
        String provider = StringUtils.defaultIfBlank(modelConfig.getProvider(), "dashscope").trim().toLowerCase();
        if ("responses".equals(provider)) {
            return new ResponsesModel(modelConfig.getApiKey(), modelConfig.getModelName(), modelConfig.getBaseUrl(),
                    modelConfig.isStream(), modelConfig.getReasoningEffort(), modelConfig.getResponsesTimeoutSeconds());
        }
        if ("openai".equals(provider)) {
            OpenAIChatModel.Builder builder = OpenAIChatModel.builder()
                    .apiKey(modelConfig.getApiKey())
                    .modelName(modelConfig.getModelName())
                    .stream(modelConfig.isStream())
                    .formatter(new OpenAIChatFormatter());
            if (StringUtils.isNotBlank(modelConfig.getBaseUrl())) {
                builder.baseUrl(modelConfig.getBaseUrl());
            }
            return builder.build();
        }
        if (!"dashscope".equals(provider)) {
            throw new IllegalArgumentException("Unsupported model provider; use responses, openai or dashscope");
        }
        DashScopeChatModel.Builder builder = DashScopeChatModel.builder()
                .apiKey(modelConfig.getApiKey())
                .modelName(modelConfig.getModelName())
                .stream(modelConfig.isStream())
                .enableThinking(modelConfig.isEnableThinking())
                .formatter(new DashScopeChatFormatter());
        if (StringUtils.isNotBlank(modelConfig.getBaseUrl())) {
            builder.baseUrl(modelConfig.getBaseUrl());
        }
        return builder.build();
    }

    /**
     * 构造工具配置：内置本系统 MCP 服务（代码写死），合并固定目录 tools.json 中额外声明的 MCP 服务。
     */
    ToolsConfig buildToolsConfig(String userId) {
        ToolsConfig toolsConfig = loadWorkspaceToolsConfig();
        String mcpUrl = resolveInternalMcpUrl();
        McpServerConfig dataroomServer = new McpServerConfig();
        dataroomServer.setTransport("streamableHttp");
        dataroomServer.setUrl(mcpUrl);
        dataroomServer.setHeaders(Map.of("Authorization", "Bearer " + internalMcpTokenService.getOrCreateToken(userId)));
        Map<String, McpServerConfig> servers = toolsConfig.getMcpServers() == null
                ? new LinkedHashMap<>() : new LinkedHashMap<>(toolsConfig.getMcpServers());
        // 内置服务固定覆盖同名配置
        servers.put(agentProperties.getMcpServerName(), dataroomServer);
        toolsConfig.setMcpServers(servers);
        return toolsConfig;
    }

    /**
     * 读取固定工作区下的 tools.json（可选），仅作为额外 MCP 服务的扩展入口；解析失败时忽略。
     */
    private ToolsConfig loadWorkspaceToolsConfig() {
        Path toolsJson = workspacePath.resolve("tools.json");
        if (!Files.isRegularFile(toolsJson)) {
            return new ToolsConfig();
        }
        try {
            ToolsConfig config = MAPPER.readValue(toolsJson.toFile(), ToolsConfig.class);
            return config == null ? new ToolsConfig() : config;
        } catch (IOException e) {
            log.error(ExceptionUtils.getStackTrace(e));
            return new ToolsConfig();
        }
    }

    private String resolveInternalMcpUrl() {
        String port = environment.getProperty("local.server.port");
        if (StringUtils.isBlank(port)) {
            port = environment.getProperty("server.port", "8081");
        }
        String contextPath = environment.getProperty("server.servlet.context-path", "");
        return "http://127.0.0.1:" + port + contextPath + "/mcp";
    }

    /**
     * 从 classpath 种子目录加载默认系统提示词；资源缺失或读取失败时返回 null。
     */
    private String loadClasspathSystemPrompt() {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(SYS_PROMPT_RESOURCE)) {
            if (in == null) {
                log.warn("Agent 系统提示词资源缺失：{}", SYS_PROMPT_RESOURCE);
                return null;
            }
            String content = new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
            if (StringUtils.isBlank(content)) {
                log.warn("Agent 系统提示词资源内容为空：{}", SYS_PROMPT_RESOURCE);
                return null;
            }
            return content;
        } catch (IOException e) {
            log.error(ExceptionUtils.getStackTrace(e));
            return null;
        }
    }

    /**
     * 解析实际生效的系统提示词：工作区覆盖文件（{@value #SYS_PROMPT_OVERRIDE_FILE}）优先，其次 classpath 默认内容。
     */
    private String resolveSystemPrompt() {
        Path override = workspacePath.resolve(SYS_PROMPT_OVERRIDE_FILE);
        if (Files.isRegularFile(override)) {
            try {
                String content = Files.readString(override, StandardCharsets.UTF_8).strip();
                if (StringUtils.isNotBlank(content)) {
                    return content;
                }
            } catch (IOException e) {
                log.error(ExceptionUtils.getStackTrace(e));
            }
        }
        return defaultSystemPrompt;
    }

    /**
     * 从 classpath 种子目录补齐工作区文件，已存在的文件不覆盖（允许用户在工作区中调整）。
     */
    private void seedWorkspace() {
        for (String relative : SEED_FILES) {
            Path target = workspacePath.resolve(relative);
            if (Files.exists(target)) {
                continue;
            }
            String resourcePath = "agent-workspace/" + relative;
            try (InputStream in = getClass().getClassLoader().getResourceAsStream(resourcePath)) {
                if (in == null) {
                    log.warn("Agent 工作区种子资源缺失：{}", resourcePath);
                    continue;
                }
                Files.createDirectories(target.getParent());
                Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                log.error(ExceptionUtils.getStackTrace(e));
            }
        }
        log.info("Agent 工作区目录：{}", workspacePath);
    }
}

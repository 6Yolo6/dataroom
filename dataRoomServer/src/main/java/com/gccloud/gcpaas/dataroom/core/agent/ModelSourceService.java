package com.gccloud.gcpaas.dataroom.core.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gccloud.gcpaas.dataroom.core.exception.DataRoomException;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.*;

/** Server-owned model sources. Public DTOs never contain plaintext or encrypted credentials. */
@Service
@Slf4j
public class ModelSourceService {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final SecureRandom RANDOM = new SecureRandom();
    @Resource private AgentProperties properties;
    private Path directory;
    private Document document = new Document();
    private Runnable onChange = () -> {};

    @Getter @Setter
    public static class SourceInput {
        private String id;
        private String name;
        private String provider = "responses";
        private String modelName;
        private String baseUrl;
        @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
        private String apiKey;
        private boolean enabled = true;
        private boolean stream = true;
        private String reasoningEffort = "";
        private boolean enableThinking;
        private int maxIters = 30;
        private int responsesTimeoutSeconds = 300;
    }
    @Getter @Setter
    public static class StoredSource {
        private String id, name, provider, modelName, baseUrl, encryptedApiKey, reasoningEffort = "";
        private boolean enabled = true, stream = true, enableThinking;
        private int maxIters = 30, responsesTimeoutSeconds = 300;
    }
    @Getter @Setter
    public static class Document {
        private int version = 1;
        private String defaultSourceId = "";
        private List<StoredSource> sources = new ArrayList<>();
    }
    public record SourceView(String id, String name, String provider, String modelName, String baseUrl,
                             boolean apiKeyConfigured, boolean enabled, boolean stream, String reasoningEffort,
                             boolean enableThinking, int maxIters, int responsesTimeoutSeconds) {}
    public record SourceList(String defaultSourceId, List<SourceView> sources, boolean canManage) {}

    @PostConstruct public synchronized void init() {
        directory = Path.of(properties.getModelStoreDir()).toAbsolutePath().normalize();
        Path workspace = Path.of(properties.getWorkspaceDir()).toAbsolutePath().normalize();
        if (directory.startsWith(workspace)) throw new IllegalStateException("Model credential store must be outside the Agent workspace");
        try {
            if (Files.exists(directory.resolve("sources.json"))) {
                document = JSON.readValue(directory.resolve("sources.json").toFile(), Document.class);
                if (document == null || document.version != 1 || document.sources == null) throw new IllegalStateException("Invalid model source store version");
                if (!document.sources.isEmpty() && !Files.isRegularFile(directory.resolve("master.key"))) throw new IllegalStateException("Model source encryption key is missing; restore the original key");
            }
        } catch (Exception e) {
            log.error("Cannot load model source configuration ({})", e.getClass().getSimpleName());
            throw new IllegalStateException("Cannot load model source configuration; check the protected configuration directory");
        }
    }

    public synchronized void setChangeListener(Runnable listener) { onChange = listener; }
    public synchronized List<String> sourceIds() { return document.sources.stream().map(s -> s.id).toList(); }
    public synchronized boolean hasDefault() { return !document.defaultSourceId.isBlank(); }
    public synchronized String defaultSourceId() { return document.defaultSourceId; }
    public synchronized SourceList list(boolean canManage) {
        return new SourceList(document.defaultSourceId, document.sources.stream().map(this::view).toList(), canManage);
    }
    public synchronized SourceView save(SourceInput input) {
        require(input != null, "模型源配置不能为空");
        String name = text(input.name, "来源名称", 80), provider = text(input.provider, "协议", 30).toLowerCase(Locale.ROOT);
        require(Set.of("responses", "openai", "dashscope").contains(provider), "协议必须为 responses、openai 或 dashscope");
        String model = text(input.modelName, "模型名称", 160), url = text(input.baseUrl, "API 地址", 2048);
        try {
            URI address = URI.create(url);
            require(("http".equals(address.getScheme()) || "https".equals(address.getScheme())) && address.getHost() != null
                    && address.getUserInfo() == null && address.getQuery() == null && address.getFragment() == null,
                    "API 地址必须为 HTTP(S) 地址，不能包含密码、查询参数或片段");
        } catch (IllegalArgumentException e) {
            log.debug("Invalid model source URL ({})", e.getClass().getSimpleName());
            throw new DataRoomException("API 地址格式不正确");
        }
        require(input.maxIters >= 1 && input.maxIters <= 60, "最大工具轮数须为 1—60");
        require(input.responsesTimeoutSeconds >= 1 && input.responsesTimeoutSeconds <= 1800, "超时须为 1—1800 秒");
        String effort = input.reasoningEffort == null ? "" : input.reasoningEffort.trim();
        require(Set.of("", "none", "minimal", "low", "medium", "high", "xhigh").contains(effort), "推理强度不正确");
        StoredSource existing = input.id == null || input.id.isBlank() ? null : find(input.id);
        require(existing != null || document.sources.size() < 30, "最多保存 30 个模型源");
        StoredSource source = new StoredSource();
        source.id = existing == null ? "src_" + UUID.randomUUID().toString().replace("-", "") : existing.id;
        source.name = name; source.provider = provider; source.modelName = model; source.baseUrl = url;
        source.enabled = input.enabled; source.stream = input.stream; source.reasoningEffort = effort;
        source.enableThinking = input.enableThinking; source.maxIters = input.maxIters; source.responsesTimeoutSeconds = input.responsesTimeoutSeconds;
        if (input.apiKey != null && !input.apiKey.isBlank()) {
            require(input.apiKey.length() <= 8192 && !input.apiKey.matches("(?s).*\\p{Cntrl}.*"), "API Key 长度或字符不正确");
            source.encryptedApiKey = encrypt(input.apiKey.trim(), source.id);
        } else {
            require(existing != null && existing.encryptedApiKey != null, "新增模型源需要填写 API Key；编辑时留空可保留原 Key");
            source.encryptedApiKey = existing.encryptedApiKey;
        }
        Document next = copyDocument();
        next.sources.removeIf(s -> s.id.equals(source.id)); next.sources.add(source);
        chooseDefault(next); commit(next); onChange.run();
        return view(source);
    }
    public synchronized void delete(String id) {
        find(id); Document next = copyDocument(); next.sources.removeIf(s -> s.id.equals(id));
        chooseDefault(next); commit(next); onChange.run();
    }
    public synchronized void setDefault(String id) {
        requireAvailable(id); Document next = copyDocument(); next.defaultSourceId = id; commit(next);
    }
    public synchronized void requireAvailable(String id) {
        StoredSource source = find(id); require(source.enabled, "该模型源已停用，请新建任务并选择可用模型源");
    }
    public synchronized AgentProperties.Model resolve(String id) {
        requireAvailable(id); StoredSource source = find(id);
        AgentProperties.Model model = new AgentProperties.Model();
        model.setProvider(source.provider); model.setModelName(source.modelName); model.setBaseUrl(source.baseUrl);
        model.setApiKey(decrypt(source.encryptedApiKey, source.id)); model.setStream(source.stream);
        model.setReasoningEffort(source.reasoningEffort); model.setEnableThinking(source.enableThinking);
        model.setMaxIters(source.maxIters); model.setResponsesTimeoutSeconds(source.responsesTimeoutSeconds);
        return model;
    }
    private SourceView view(StoredSource s) {
        return new SourceView(s.id,s.name,s.provider,s.modelName,s.baseUrl,s.encryptedApiKey != null,s.enabled,s.stream,
                s.reasoningEffort,s.enableThinking,s.maxIters,s.responsesTimeoutSeconds);
    }
    private StoredSource find(String id) {
        return document.sources.stream().filter(s -> s.id.equals(id)).findFirst()
                .orElseThrow(() -> new DataRoomException("模型源不存在，请刷新模型列表",404));
    }
    private Document copyDocument() {
        Document next = new Document(); next.defaultSourceId = document.defaultSourceId; next.sources = new ArrayList<>(document.sources); return next;
    }
    private void chooseDefault(Document next) {
        if (next.sources.stream().noneMatch(s -> s.enabled && s.id.equals(next.defaultSourceId)))
            next.defaultSourceId = next.sources.stream().filter(s -> s.enabled).map(s -> s.id).findFirst().orElse("");
    }
    private void commit(Document next) {
        try {
            Files.createDirectories(directory); restrict(directory, true);
            Path temporary = Files.createTempFile(directory,"sources-",".tmp");
            try {
                restrict(temporary,false); JSON.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(),next);
                try { Files.move(temporary,directory.resolve("sources.json"),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING); }
                catch (AtomicMoveNotSupportedException e) {
                    log.debug("Atomic model source replacement unavailable ({})", e.getClass().getSimpleName());
                    Files.move(temporary,directory.resolve("sources.json"),StandardCopyOption.REPLACE_EXISTING);
                }
            } finally { Files.deleteIfExists(temporary); }
            document = next;
        } catch (Exception e) {
            log.error("Cannot save model sources ({})",e.getClass().getSimpleName());
            throw new DataRoomException("模型源保存失败，请检查配置目录权限");
        }
    }
    private byte[] key() throws Exception {
        Files.createDirectories(directory); restrict(directory,true); Path path = directory.resolve("master.key");
        if (!Files.exists(path)) {
            require(document.sources.isEmpty(), "模型源加密密钥丢失，请恢复原密钥文件");
            byte[] bytes = new byte[32]; RANDOM.nextBytes(bytes);
            Files.writeString(path,Base64.getEncoder().encodeToString(bytes),StandardOpenOption.CREATE_NEW); restrict(path,false);
        }
        byte[] bytes = Base64.getDecoder().decode(Files.readString(path).trim());
        if (bytes.length != 32) throw new IllegalStateException("Invalid model encryption key");
        return bytes;
    }
    private String encrypt(String plain,String id) {
        try {
            byte[] nonce = new byte[12]; RANDOM.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(key(),"AES"),new GCMParameterSpec(128,nonce));
            cipher.updateAAD(id.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(nonce)+"."+Base64.getEncoder().encodeToString(cipher.doFinal(plain.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception e) {
            log.error("Cannot encrypt model credential ({})",e.getClass().getSimpleName()); throw new DataRoomException("模型 Key 加密失败");
        }
    }
    private String decrypt(String encrypted,String id) {
        try {
            String[] parts = encrypted.split("\\.",2); Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(key(),"AES"),new GCMParameterSpec(128,Base64.getDecoder().decode(parts[0])));
            cipher.updateAAD(id.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return new String(cipher.doFinal(Base64.getDecoder().decode(parts[1])),java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.error("Cannot decrypt model credential ({})",e.getClass().getSimpleName()); throw new DataRoomException("模型 Key 无法解密，请检查密钥文件或重新填写 Key");
        }
    }
    private void restrict(Path path,boolean folder) throws Exception {
        if (Files.getFileStore(path).supportsFileAttributeView("posix"))
            Files.setPosixFilePermissions(path,PosixFilePermissions.fromString(folder ? "rwx------" : "rw-------"));
    }
    private static String text(String value,String label,int limit) {
        require(value != null && !value.isBlank() && value.trim().length() <= limit && !value.matches("(?s).*\\p{Cntrl}.*"),label+"不能为空、过长或包含控制字符"); return value.trim();
    }
    private static void require(boolean ok,String message) { if (!ok) throw new DataRoomException(message); }
}

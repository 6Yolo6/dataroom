package com.gccloud.gcpaas.dataroom.core.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gccloud.gcpaas.dataroom.core.exception.DataRoomException;
import com.gccloud.gcpaas.dataroom.core.constant.DataRoomRole;
import io.agentscope.core.model.*;
import org.apache.shiro.authz.annotation.RequiresRoles;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Flux;
import java.nio.file.*;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ModelSourceServiceTest {
    @TempDir Path root;
    private AgentProperties properties;
    private ModelSourceService service;
    @BeforeEach void init() {
        properties=new AgentProperties();properties.setWorkspaceDir(root.resolve("workspace").toString());properties.setModelStoreDir(root.resolve("protected-models").toString());
        service=newService();
    }
    private ModelSourceService newService() {
        ModelSourceService value=new ModelSourceService();ReflectionTestUtils.setField(value,"properties",properties);value.init();return value;
    }
    private ModelSourceService.SourceInput source(String name,String key) {
        var source=new ModelSourceService.SourceInput();source.setName(name);source.setModelName(name+"-model");source.setBaseUrl("https://gateway.test/v1");source.setApiKey(key);return source;
    }
    @Test void twoIndependentSourcesPersistAcrossRestartWithoutLeakingCredentials() throws Exception {
        String one=service.save(source("one","test-secret-one")).id();String two=service.save(source("two","test-secret-two")).id();
        service.setDefault(two);
        String publicJson=new ObjectMapper().writeValueAsString(service.list(true));
        String disk=Files.readString(root.resolve("protected-models/sources.json"));
        for(String text:List.of(publicJson,disk)) {assertFalse(text.contains("test-secret-one"));assertFalse(text.contains("test-secret-two"));}
        assertFalse(publicJson.contains("encryptedApiKey"));assertFalse(publicJson.contains("master.key"));
        var reloaded=newService();assertEquals(two,reloaded.defaultSourceId());assertEquals("test-secret-one",reloaded.resolve(one).getApiKey());assertEquals("test-secret-two",reloaded.resolve(two).getApiKey());
    }
    @Test void editingBlankKeyRetainsItAndExplicitReplacementChangesIt() {
        var input=source("one","test-first-key");var saved=service.save(input);input.setId(saved.id());input.setApiKey("");input.setModelName("new-model");service.save(input);
        assertEquals("test-first-key",service.resolve(saved.id()).getApiKey());assertEquals("new-model",service.resolve(saved.id()).getModelName());
        input.setApiKey("replacement-key");service.save(input);assertEquals("replacement-key",service.resolve(saved.id()).getApiKey());
    }
    @Test void emptyOrInvalidNewSourceDoesNotCreateConfiguration() {
        var input=source("one","");assertThrows(DataRoomException.class,()->service.save(input));
        input.setApiKey("a-test-key");input.setProvider("response");assertThrows(DataRoomException.class,()->service.save(input));
        input.setProvider("responses");input.setBaseUrl("invalid");assertThrows(DataRoomException.class,()->service.save(input));assertTrue(service.list(true).sources().isEmpty());
    }
    @Test void urlCredentialsQueryAndInvalidOptionsAreRejected() {
        var input=source("one","a-test-key");
        for(String url:List.of("https://user:secret@gateway.test/v1","https://gateway.test/v1?token=secret","file:///tmp/model","https://gateway.test/v1#fragment")) {
            input.setBaseUrl(url);assertThrows(DataRoomException.class,()->service.save(input));
        }
        input.setBaseUrl("https://gateway.test/v1");input.setMaxIters(61);assertThrows(DataRoomException.class,()->service.save(input));
        input.setMaxIters(30);input.setResponsesTimeoutSeconds(1801);assertThrows(DataRoomException.class,()->service.save(input));
    }
    @Test void disablingAndDeletingDefaultsSelectAvailableSource() {
        var first=source("one","one-key");String one=service.save(first).id();String two=service.save(source("two","two-key")).id();assertEquals(one,service.defaultSourceId());
        first.setId(one);first.setApiKey("");first.setEnabled(false);service.save(first);assertEquals(two,service.defaultSourceId());assertThrows(DataRoomException.class,()->service.resolve(one));
        service.delete(two);assertFalse(service.hasDefault());assertThrows(DataRoomException.class,()->service.resolve(two));assertThrows(DataRoomException.class,()->service.setDefault(one));
    }
    @Test void ciphertextCannotBeMovedBetweenSources() throws Exception {
        String one=service.save(source("one","one-key")).id();String two=service.save(source("two","two-key")).id();
        Path file=root.resolve("protected-models/sources.json");ObjectMapper mapper=new ObjectMapper();var doc=mapper.readTree(Files.readString(file));
        ((com.fasterxml.jackson.databind.node.ObjectNode)doc.path("sources").get(1)).put("encryptedApiKey",doc.path("sources").get(0).path("encryptedApiKey").asText());mapper.writeValue(file.toFile(),doc);
        var reloaded=newService();assertEquals("one-key",reloaded.resolve(one).getApiKey());assertThrows(DataRoomException.class,()->reloaded.resolve(two));
    }
    @Test void missingEncryptionKeyIsNotSilentlyReplaced() throws Exception {
        service.save(source("one","one-key"));Files.delete(root.resolve("protected-models/master.key"));
        assertThrows(IllegalStateException.class,this::newService);assertFalse(Files.exists(root.resolve("protected-models/master.key")));
    }
    @Test void configurationCannotLiveInAgentReadableWorkspace() {
        properties.setModelStoreDir(root.resolve("workspace/private").toString());assertThrows(IllegalStateException.class,this::newService);
    }
    @Test void perSourceModelKeepsSnapshotAndDisableRevokesFurtherCalls() {
        var input=source("one","one-key");String id=service.save(input).id();Model delegate=mock(Model.class);when(delegate.getModelName()).thenReturn("one-model");when(delegate.stream(any(),any(),any())).thenReturn(Flux.just(ChatResponse.builder().build()));
        var model=new SourceBoundModel(id,service,delegate);model.stream(List.of(),List.of(),null).blockLast();
        input.setId(id);input.setApiKey("");input.setEnabled(false);service.save(input);
        assertThrows(DataRoomException.class,()->model.stream(List.of(),List.of(),null).blockLast());verify(delegate,times(1)).stream(any(),any(),any());
    }
    @Test void sourceChangesNotifyRoutingRegistryWithoutRestart() {
        Runnable listener=mock(Runnable.class);service.setChangeListener(listener);String id=service.save(source("one","one-key")).id();service.delete(id);verify(listener,times(2)).run();
    }
    @Test void managementEndpointsRequireManagerAndListRequiresDeveloper() throws Exception {
        assertEquals(DataRoomRole.DEVELOPER,ModelSourceController.class.getMethod("list").getAnnotation(RequiresRoles.class).value()[0]);
        assertEquals(DataRoomRole.MANAGER,ModelSourceController.class.getMethod("save",ModelSourceService.SourceInput.class).getAnnotation(RequiresRoles.class).value()[0]);
        for(String action:List.of("delete","setDefault"))assertEquals(DataRoomRole.MANAGER,ModelSourceController.class.getMethod(action,String.class).getAnnotation(RequiresRoles.class).value()[0]);
    }
}

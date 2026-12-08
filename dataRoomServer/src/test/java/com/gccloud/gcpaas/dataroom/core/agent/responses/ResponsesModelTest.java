package com.gccloud.gcpaas.dataroom.core.agent.responses;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import io.agentscope.core.agent.accumulator.ReasoningContext;
import io.agentscope.core.message.*;
import io.agentscope.core.model.*;
import io.agentscope.core.model.transport.HttpTransport;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import reactor.core.publisher.Flux;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

import static com.gccloud.gcpaas.dataroom.core.agent.responses.ResponsesCodec.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ResponsesModelTest {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ResponsesModelTest.class);
    private HttpServer server;
    private String base;
    private Function<JsonNode, Reply> handler;
    private final List<JsonNode> received = new CopyOnWriteArrayList<>();
    private final List<String> paths = new CopyOnWriteArrayList<>();
    record Reply(int code, boolean stream, String body) {}

    @BeforeEach void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] bytes = exchange.getRequestBody().readAllBytes();
            JsonNode request = parse(new String(bytes, StandardCharsets.UTF_8));
            received.add(request); paths.add(exchange.getRequestURI().getPath());
            Reply reply = handler.apply(request);
            byte[] response = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", reply.stream() ? "text/event-stream; charset=utf-8" : "application/json");
            exchange.sendResponseHeaders(reply.code(), reply.stream() ? 0 : response.length);
            exchange.getResponseBody().write(response); exchange.close();
        });
        server.start(); base = "http://127.0.0.1:" + server.getAddress().getPort() + "/api/v1";
    }
    @AfterEach void stop() { server.stop(0); }
    private ResponsesModel model(boolean stream) { return new ResponsesModel("local-test-key", "test-model", base, stream, null, 3); }
    private List<Msg> user() { return List.of(Msg.builder().role(MsgRole.USER).textContent("查询页面").build()); }
    private Map<String, Object> message(String text) { return Map.of("type","message","role","assistant","id","msg_1","status","completed","content",List.of(Map.of("type","output_text","text",text,"annotations",List.of()))); }
    private Map<String, Object> call(String id, String name, String args) { return Map.of("type","function_call","id","fc_"+id,"call_id",id,"name",name,"arguments",args,"status","completed"); }
    private Map<String, Object> response(Object... items) { return Map.of("id","resp_1","status","completed","output",List.of(items),"usage",Map.of("input_tokens",12,"output_tokens",8,"input_tokens_details",Map.of("cached_tokens",3),"output_tokens_details",Map.of("reasoning_tokens",2))); }
    private String event(String type, Map<String, Object> fields) { Map<String, Object> value = new LinkedHashMap<>(fields); value.put("type",type); return "event: "+type+"\ndata: "+stringify(value)+"\n\n"; }
    private String completed(Map<String, Object> response) { return event("response.completed",Map.of("response",response))+"data: [DONE]\n\n"; }
    private Msg collect(List<ChatResponse> chunks) { ReasoningContext context = new ReasoningContext("test");chunks.forEach(context::processChunk);return context.buildFinalMessage(); }

    @Test void endpointJoiningSupportsRootVersionAndExactEndpoint() {
        assertEquals("https://example.test/v1/responses",endpoint("https://example.test").toString());
        assertEquals("https://example.test/v1/responses",endpoint("https://example.test/v1/").toString());
        assertEquals("https://example.test/gateway/v2/responses",endpoint("https://example.test/gateway/v2").toString());
        assertEquals("https://example.test/v1/responses",endpoint("https://example.test/v1/responses/").toString());
        assertThrows(ProtocolException.class,()->endpoint("https://example.test/v1?key=secret"));
        assertThrows(ProtocolException.class,()->endpoint("https://user:secret@example.test/v1"));
    }

    @Test void wireSchemaIsResponsesAndOptionalMcpFieldsRemainOptional() {
        handler = req -> new Reply(200,false,stringify(response(message("完成"))));
        ToolSchema tool = ToolSchema.builder().name("listPages").description("list").parameters(Map.of("type","object","properties",Map.of("name",Map.of("type","string")),"required",List.of())).build();
        GenerateOptions options = GenerateOptions.builder().maxCompletionTokens(1000).reasoningEffort("low").toolChoice(new ToolChoice.Specific("listPages")).build();
        model(false).stream(user(),List.of(tool),options).blockLast(Duration.ofSeconds(5));
        JsonNode request = received.get(0);
        assertEquals("/api/v1/responses",paths.get(0));assertFalse(request.has("messages"));assertFalse(request.path("store").asBoolean());
        assertEquals("reasoning.encrypted_content",request.path("include").get(0).asText());
        JsonNode spec = request.path("tools").get(0);assertEquals("function",spec.path("type").asText());assertEquals("listPages",spec.path("name").asText());assertFalse(spec.has("function"));assertFalse(spec.path("strict").asBoolean());
        assertEquals(0,spec.path("parameters").path("required").size());assertEquals("listPages",request.path("tool_choice").path("name").asText());assertEquals(1000,request.path("max_output_tokens").asInt());assertEquals("low",request.path("reasoning").path("effort").asText());
    }

    @Test void nonStreamingMapsTextAndUsage() {
        handler = req -> new Reply(200,false,stringify(response(message("文本答复"))));
        ChatResponse last = model(false).stream(user(),null,null).blockLast(Duration.ofSeconds(5));
        assertEquals("文本答复",((TextBlock)last.getContent().get(0)).getText());assertEquals("stop",last.getFinishReason());
        assertEquals(12,last.getUsage().getInputTokens());assertEquals(3,last.getUsage().getCachedTokens());assertEquals(2,last.getUsage().getReasoningTokens());
    }

    @Test void streamedTextIsDeltaAndFinalSnapshotDoesNotDuplicateIt() {
        handler = req -> new Reply(200,true,event("response.output_text.delta",Map.of("delta","你好"))+event("response.output_text.delta",Map.of("delta","世界"))+completed(response(message("你好世界"))));
        List<ChatResponse> chunks=model(true).stream(user(),null,null).collectList().block(Duration.ofSeconds(5));
        assertEquals(1,chunks.stream().map(ChatResponse::getId).distinct().count());
        Msg msg = collect(chunks);
        assertEquals("你好世界",msg.getFirstContentBlock(TextBlock.class).getText());
        assertFalse(received.get(0).has("previous_response_id"));
    }

    @Test void twoToolCallsAndEncryptedReasoningSurviveTheRealAgentAccumulatorAndRoundTrip() {
        Map<String,Object> reasoning=Map.of("type","reasoning","id","rs_1","summary",List.of(),"encrypted_content","opaque-encrypted-reasoning");
        Map<String,Object> one=call("call_1","listPages","{\"name\":\"年度\",\"parentCode\":\"root\"}");
        Map<String,Object> two=call("call_2","getComponentConfig","{\"componentName\":\"DrEcharts\"}");
        handler = req -> {
            if (received.size()>1) return new Reply(200,true,completed(response(message("工具结果已读取"))));
            String start=event("response.output_item.added",Map.of("output_index",1,"item",Map.of("type","function_call","id","fc_1","call_id","call_1","name","listPages","arguments","")));
            return new Reply(200,true,start+event("response.function_call_arguments.delta",Map.of("output_index",1,"delta","{\"name\":"))+event("response.function_call_arguments.delta",Map.of("output_index",1,"delta","\"年度\",\"parentCode\":\"root\"}"))+completed(response(reasoning,one,two)));
        };
        ResponsesModel model=model(true);
        Msg assistant=collect(model.stream(user(),null,null).collectList().block(Duration.ofSeconds(5)));
        List<ToolUseBlock> tools=assistant.getContent().stream().filter(ToolUseBlock.class::isInstance).map(ToolUseBlock.class::cast).toList();
        assertEquals(2,tools.size());assertEquals("call_1",tools.get(0).getId());assertEquals("年度",tools.get(0).getInput().get("name"));
        Msg results=Msg.builder().role(MsgRole.TOOL).content(List.of(new ToolResultBlock("call_1","listPages",TextBlock.builder().text("[]").build()),new ToolResultBlock("call_2","getComponentConfig",TextBlock.builder().text("{\"fields\":[]}").build()))).build();
        model.stream(List.of(user().get(0),assistant,results),null,null).blockLast(Duration.ofSeconds(5));
        JsonNode input=received.get(1).path("input");assertEquals(6,input.size());
        assertEquals("reasoning",input.get(1).path("type").asText());assertEquals("opaque-encrypted-reasoning",input.get(1).path("encrypted_content").asText());
        assertEquals("call_1",input.get(2).path("call_id").asText());assertEquals("function_call_output",input.get(4).path("type").asText());assertEquals("call_1",input.get(4).path("call_id").asText());assertEquals("[]",input.get(4).path("output").asText());
    }

    @ParameterizedTest @ValueSource(strings={"response.failed","response.incomplete","error"})
    void unsuccessfulStreamNeverExposesExecutableToolCalls(String type) {
        handler = req -> new Reply(200,true,event("response.output_item.done",Map.of("output_index",0,"item",call("c1","writePage","{}")))+event(type,Map.of("message","local-test-key must not leak")));
        List<ChatResponse> chunks=new ArrayList<>();
        RuntimeException error=assertThrows(RuntimeException.class,()->model(true).stream(user(),null,null).doOnNext(chunks::add).blockLast(Duration.ofSeconds(5)));
        assertFalse(error.getMessage().contains("local-test-key"));assertTrue(chunks.stream().flatMap(c->c.getContent().stream()).noneMatch(ToolUseBlock.class::isInstance));assertEquals(1,received.size());
    }

    @ParameterizedTest @ValueSource(strings={"{bad-json}","[]","null"})
    void malformedToolArgumentsAreRejectedBeforeAnyCallsAreEmitted(String args) {
        handler=req->new Reply(200,true,completed(response(call("valid","first","{}"),call("bad","second",args))));
        List<ChatResponse> chunks=new ArrayList<>();assertThrows(RuntimeException.class,()->model(true).stream(user(),null,null).doOnNext(chunks::add).blockLast(Duration.ofSeconds(5)));
        assertTrue(chunks.isEmpty());
    }

    @ParameterizedTest @ValueSource(strings={"", "data: [DONE]\n\n"})
    void brokenOrPrematurelyTerminatedStreamCannotCompleteATool(String ending) {
        handler=req->new Reply(200,true,event("response.output_item.done",Map.of("output_index",0,"item",call("c1","writePage","{}")))+ending);
        assertThrows(RuntimeException.class,()->model(true).stream(user(),null,null).blockLast(Duration.ofSeconds(5)));assertEquals(1,received.size());
    }

    @Test void streamedPrefixMismatchFailsInsteadOfDuplicatingOrReplacingText() {
        handler=req->new Reply(200,true,event("response.output_text.delta",Map.of("delta","prefix"))+completed(response(message("different"))));
        assertThrows(RuntimeException.class,()->model(true).stream(user(),null,null).blockLast(Duration.ofSeconds(5)));
    }

    @Test void httpFailureDoesNotEchoResponseBodyOrCredentialsAndDoesNotRetry() {
        handler=req->new Reply(401,true,"{\"error\":\"local-test-key private request details\"}");
        RuntimeException error=assertThrows(RuntimeException.class,()->model(true).stream(user(),null,null).blockLast(Duration.ofSeconds(5)));
        assertFalse(error.getMessage().contains("local-test-key"));assertFalse(error.getMessage().contains("private request"));assertEquals(1,received.size());
    }

    @Test void cancellationPropagatesToUpstreamWithoutRetry() {
        HttpTransport transport=mock(HttpTransport.class);AtomicBoolean cancelled=new AtomicBoolean();
        when(transport.stream(any())).thenReturn(Flux.<String>never().doOnCancel(()->cancelled.set(true)));
        var subscription=new ResponsesModel("key","model",base,true,null,3,transport).stream(user(),null,null).subscribe();subscription.dispose();
        assertTrue(cancelled.get());verify(transport,times(1)).stream(any());
    }

    @Test void idleTimeoutTerminatesWithoutRetry() {
        HttpTransport transport=mock(HttpTransport.class);AtomicBoolean cancelled=new AtomicBoolean();when(transport.stream(any())).thenReturn(Flux.<String>never().doOnCancel(()->cancelled.set(true)));
        RuntimeException error=assertThrows(RuntimeException.class,()->new ResponsesModel("key","model",base,true,null,1,transport).stream(user(),null,null).blockLast(Duration.ofSeconds(3)));
        assertTrue(cancelled.get());assertTrue(error.getMessage().contains("Timeout"));
        assertTrue(error.getMessage().contains("timeout_seconds=1"));assertTrue(error.getMessage().contains("phase=first_event"));
        verify(transport,times(1)).stream(any());
    }

    @Test void actualStreamingConnectionCanOutliveItsIdleBudgetWhileDataContinues() {
        server.createContext("/timing", exchange -> {
            received.add(parse(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            try {
                for (int i = 0; i < 8; i++) {
                    exchange.getResponseBody().write(event("response.output_text.delta", Map.of("delta", "x")).getBytes(StandardCharsets.UTF_8));
                    exchange.getResponseBody().flush();
                    Thread.sleep(200);
                }
                exchange.getResponseBody().write(completed(response(message("xxxxxxxx"))).getBytes(StandardCharsets.UTF_8));
            } catch (InterruptedException e) { log.debug("Test stream interrupted", e); Thread.currentThread().interrupt(); }
            finally { exchange.close(); }
        });
        long start = System.nanoTime();
        List<ChatResponse> chunks = new ResponsesModel("key", "model", base.replace("/api/v1", "/timing"), true, null, 1)
                .stream(user(), null, null).collectList().block(Duration.ofSeconds(6));
        assertEquals("xxxxxxxx", collect(chunks).getFirstContentBlock(TextBlock.class).getText());
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toMillis() >= 1400);
        assertEquals(1, received.size());
    }

    @Test void actualStreamIdleTimeoutReportsPhaseAndNeverEmitsPendingToolCalls() throws Exception {
        CountDownLatch sent = new CountDownLatch(1);
        server.createContext("/timing", exchange -> {
            received.add(parse(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            try {
                exchange.getResponseBody().write(event("response.output_item.done", Map.of("output_index", 0,
                        "item", call("pending", "writePage", "{}"))).getBytes(StandardCharsets.UTF_8));
                exchange.getResponseBody().flush(); sent.countDown();
                Thread.sleep(1600);
            } catch (InterruptedException e) { log.debug("Test stream interrupted", e); Thread.currentThread().interrupt(); }
            finally { exchange.close(); }
        });
        List<ChatResponse> chunks = new ArrayList<>();
        RuntimeException error = assertThrows(RuntimeException.class, () -> new ResponsesModel("key", "model",
                base.replace("/api/v1", "/timing"), true, null, 1).stream(user(), null, null)
                .doOnNext(chunks::add).blockLast(Duration.ofSeconds(5)));
        assertTrue(sent.await(1, TimeUnit.SECONDS));
        assertTrue(error.getMessage().contains("timeout_seconds=1"), error.getMessage());
        assertTrue(error.getMessage().contains("phase=stream_idle"), error.getMessage());
        assertTrue(chunks.stream().flatMap(c -> c.getContent().stream()).noneMatch(ToolUseBlock.class::isInstance));
        assertEquals(1, received.size());
    }

    @Test void nonStreamingTimeoutReportsRequestPhaseAndCancelsWithoutRetry() throws Exception {
        HttpTransport transport = mock(HttpTransport.class);
        CountDownLatch interrupted = new CountDownLatch(1);
        when(transport.execute(any())).thenAnswer(invocation -> {
            try { Thread.sleep(3000); return null; }
            catch (InterruptedException e) { log.debug("Expected request cancellation", e); interrupted.countDown(); throw e; }
        });
        RuntimeException error = assertThrows(RuntimeException.class, () -> new ResponsesModel("key", "model", base,
                false, null, 1, transport).stream(user(), null, null).blockLast(Duration.ofSeconds(4)));
        assertTrue(error.getMessage().contains("timeout_seconds=1"));
        assertTrue(error.getMessage().contains("phase=request"));
        assertTrue(interrupted.await(1, TimeUnit.SECONDS));
        verify(transport, times(1)).execute(any());
    }

    @Test void systemUserAndImageInputMapWithoutServerSideFetch() {
        handler=req->new Reply(200,false,stringify(response(message("图片已读取"))));
        Msg system=Msg.builder().role(MsgRole.SYSTEM).textContent("系统规则").build();
        Msg user=Msg.builder().role(MsgRole.USER).content(List.of(TextBlock.builder().text("分析图片").build(),ImageBlock.builder().source(new URLSource("https://example.test/image.png")).build())).build();
        model(false).stream(List.of(system,user),null,null).blockLast(Duration.ofSeconds(5));
        JsonNode input=received.get(0).path("input");assertEquals("system",input.get(0).path("role").asText());assertEquals("input_image",input.get(1).path("content").get(1).path("type").asText());
    }

    @Test void requestStateIsPerSubscriptionAndDoesNotLeakAcrossCalls() {
        handler=req->new Reply(200,true,completed(response(message("ok"))));ResponsesModel model=model(true);
        Flux<ChatResponse> deferred=model.stream(user(),null,null);deferred.blockLast(Duration.ofSeconds(5));deferred.blockLast(Duration.ofSeconds(5));
        assertEquals(2,received.size());assertEquals(received.get(0),received.get(1));
    }

    @Test void missingCredentialsOrNameFailLocally() {
        assertThrows(RuntimeException.class,()->new ResponsesModel("","model",base,true,null,3).stream(user(),null,null).blockLast());
        assertThrows(RuntimeException.class,()->new ResponsesModel("key","",base,true,null,3).stream(user(),null,null).blockLast());assertTrue(received.isEmpty());
    }

    @Test void failedStreamRetainsSanitizedUpstreamDiagnosticsWithoutExecutingPendingTools() {
        Map<String,Object> upstreamError=Map.of("code","context_length_exceeded","type","invalid_request_error",
                "param","input","message","Context too large; key local-test-key; Authorization: Bearer sk-other-secret; password=hidden-pass; https://gateway.test/?token=hidden-query {\"input\":\"hidden-payload\"}");
        handler=req->new Reply(200,true,event("response.created",Map.of("response",Map.of("id","resp_previous")))
                +event("response.output_item.done",Map.of("output_index",0,"item",call("pending","writePage","{}")))
                +event("response.failed",Map.of("request_id","req_upstream_123","response",Map.of("id","resp_failed_123","error",upstreamError))));
        List<ChatResponse> chunks=new ArrayList<>();
        RuntimeException error=assertThrows(RuntimeException.class,()->model(true).stream(user(),null,null).doOnNext(chunks::add).blockLast(Duration.ofSeconds(5)));
        String text=error.getMessage();
        for(String expected:List.of("response.failed","trace_id=drsp_","code=context_length_exceeded","error_type=invalid_request_error","param=input","response_id=resp_failed_123","request_id=req_upstream_123","Context too large")) assertTrue(text.contains(expected),text);
        for(String secret:List.of("local-test-key","sk-other-secret","hidden-pass","hidden-query","hidden-payload")) assertFalse(text.contains(secret),text);
        assertTrue(chunks.stream().flatMap(c->c.getContent().stream()).noneMatch(ToolUseBlock.class::isInstance));assertEquals(1,received.size());
    }

    @Test void flatErrorEventRetainsErrorCodeAndMessage() {
        handler=req->new Reply(200,true,event("error",Map.of("code","rate_limit_exceeded","message","Rate limit exceeded","param","model","request_id","req_rate")));
        RuntimeException error=assertThrows(RuntimeException.class,()->model(true).stream(user(),null,null).blockLast(Duration.ofSeconds(5)));
        assertTrue(error.getMessage().contains("code=rate_limit_exceeded"));assertTrue(error.getMessage().contains("Rate limit exceeded"));assertTrue(error.getMessage().contains("request_id=req_rate"));
    }

    @Test void nestedErrorEventUsesEarlierResponseId() {
        handler=req->new Reply(200,true,event("response.created",Map.of("response",Map.of("id","resp_created")))
                +event("error",Map.of("error",Map.of("code","server_error","message","Upstream unavailable"))));
        RuntimeException error=assertThrows(RuntimeException.class,()->model(true).stream(user(),null,null).blockLast(Duration.ofSeconds(5)));
        assertTrue(error.getMessage().contains("response_id=resp_created"));assertTrue(error.getMessage().contains("code=server_error"));
    }

    @Test void incompleteRetainsReasonAndBlocksCalls() {
        handler=req->new Reply(200,true,event("response.incomplete",Map.of("response",Map.of("id","resp_incomplete","incomplete_details",Map.of("reason","max_output_tokens"),"output",List.of(call("pending","writePage","{}"))))));
        List<ChatResponse> chunks=new ArrayList<>();
        RuntimeException error=assertThrows(RuntimeException.class,()->model(true).stream(user(),null,null).doOnNext(chunks::add).blockLast(Duration.ofSeconds(5)));
        assertTrue(error.getMessage().contains("reason=max_output_tokens"));assertTrue(chunks.isEmpty());
    }

    @Test void missingUpstreamDetailsAreExplicitAndNotInvented() {
        handler=req->new Reply(200,true,event("response.failed",Map.of("response",Map.of("status","failed"))));
        RuntimeException error=assertThrows(RuntimeException.class,()->model(true).stream(user(),null,null).blockLast(Duration.ofSeconds(5)));
        assertTrue(error.getMessage().contains("Upstream supplied no error message"));assertFalse(error.getMessage().contains("code="));
    }

    @Test void nonStreamingFailureRetainsResponseError() {
        handler=req->new Reply(200,false,stringify(Map.of("id","resp_nonstream","status","failed","error",Map.of("code","server_error","message","Model generation failed"))));
        RuntimeException error=assertThrows(RuntimeException.class,()->model(false).stream(user(),null,null).blockLast(Duration.ofSeconds(5)));
        assertTrue(error.getMessage().contains("code=server_error"));assertTrue(error.getMessage().contains("response_id=resp_nonstream"));
    }

    @Test void streamingHttpErrorRetainsTypedStatusAndSanitizedJsonDetailsWithoutRetry() {
        handler=req->new Reply(429,true,stringify(Map.of("error",Map.of("code","insufficient_quota","message","Quota exhausted; local-test-key"),"request_id","req_quota")));
        RuntimeException error=assertThrows(RuntimeException.class,()->model(true).stream(user(),null,null).blockLast(Duration.ofSeconds(5)));
        assertTrue(error.getMessage().contains("http_status=429"));assertTrue(error.getMessage().contains("code=insufficient_quota"));assertTrue(error.getMessage().contains("request_id=req_quota"));assertFalse(error.getMessage().contains("local-test-key"));assertEquals(1,received.size());
    }

    @Test void nonStreamingHttpErrorRetainsRequestHeaderIdAndOmitsRawBody() {
        HttpTransport transport=mock(HttpTransport.class);
        when(transport.execute(any())).thenReturn(io.agentscope.core.model.transport.HttpResponse.builder().statusCode(400)
                .header("X-Request-Id","req_http_header").body(stringify(Map.of("error",Map.of("code","invalid_parameter","message","Unsupported parameter","param","reasoning.effort"),"output","private-output"))).build());
        RuntimeException error=assertThrows(RuntimeException.class,()->new ResponsesModel("local-test-key","test-model",base,false,null,3,transport).stream(user(),null,null).blockLast(Duration.ofSeconds(5)));
        assertTrue(error.getMessage().contains("http_status=400"));assertTrue(error.getMessage().contains("request_id=req_http_header"));assertTrue(error.getMessage().contains("param=reasoning.effort"));assertFalse(error.getMessage().contains("private-output"));verify(transport,times(1)).execute(any());
    }

    @Test void diagnosticsLogIsBoundedSingleLineAndSanitized() {
        var logger=(ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(ResponsesDiagnostics.class);
        var appender=new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();appender.start();logger.addAppender(appender);
        try {
            var diagnostics=new ResponsesDiagnostics("local-test-key", true, 300);
            var error=diagnostics.event("response.failed",JSON.valueToTree(Map.of("response",Map.of("error",Map.of("code","server_error","message","Model failed\nlocal-test-key Bearer sk-another-value "+"x".repeat(1000))))),null);
            String text=error.getMessage();assertTrue(text.length()<1100);assertFalse(text.contains("\n"));assertFalse(text.contains("local-test-key"));assertFalse(text.contains("sk-another-value"));
            assertEquals(1,appender.list.size());assertEquals(text,appender.list.get(0).getFormattedMessage());
        } finally {logger.detachAppender(appender);appender.stop();}
    }
}

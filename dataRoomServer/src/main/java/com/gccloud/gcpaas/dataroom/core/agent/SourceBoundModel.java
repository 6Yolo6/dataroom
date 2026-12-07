package com.gccloud.gcpaas.dataroom.core.agent;

import io.agentscope.core.message.Msg;
import io.agentscope.core.model.*;
import reactor.core.publisher.Flux;
import java.util.List;

/** A conversation keeps its original configuration, while disable/delete revokes subsequent calls. */
final class SourceBoundModel extends ChatModelBase {
    private final String sourceId;
    private final ModelSourceService sources;
    private final Model delegate;
    SourceBoundModel(String sourceId,ModelSourceService sources,Model delegate) {
        this.sourceId=sourceId;this.sources=sources;this.delegate=delegate;setSupportsToolChoiceSpecific(true);
    }
    @Override public String getModelName() { return delegate.getModelName(); }
    @Override protected Flux<ChatResponse> doStream(List<Msg> messages,List<ToolSchema> tools,GenerateOptions options) {
        return Flux.defer(() -> { sources.requireAvailable(sourceId); return delegate.stream(messages,tools,options); });
    }
}

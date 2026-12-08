# AgentScope compatibility artifact

AgentScope Core 2.0.5 targets victools 4.38.0, NetworkNT 2.0.0 and MCP Java SDK
0.17.2. The application uses Jackson 3 libraries and MCP Java SDK 2.x through
Spring AI. Substituting those versions causes `NoSuchMethodError` during
Harness tool registration, before a model request can be sent.

This independent Maven module keeps AgentScope's published dependency graph
and shades all AgentScope modules with their schema and MCP libraries. Harness
also references MCP types through inferred generic signatures, so it must be
processed together with Core. It relocates only those
conflicting library packages to `com.gccloud.gcpaas.agentcompat.*`. The
`io.agentscope` interfaces and the application's Spring AI dependencies keep
their original packages. Jackson 2 and Jackson 3 already have separate names.
The server packaging excludes original `io.agentscope` artifacts so runtime
class loading has exactly one copy. Their Maven dependencies still provide
shared libraries. Spring auto-configuration imports, service provider metadata and third-party license notices are retained by shade
transformers. No minimization is used because tools are loaded reflectively.

Build from the reactor root with `mvn -pl dataRoomServer -am verify`, using the
same Maven settings and JDK as the application. The package phase of this
module must run before server tests: a reactor `test` alone cannot produce the
relocated dependency. Stop a Windows application running the output JAR before
packaging it. Provider configuration tests include complete Harness startup;
the packaged application must additionally pass a Responses -> MCP smoke run.

When changing AgentScope or Spring AI versions, revalidate the dependency
graph, both MCP transports, tool schemas and the packaged application. Do not
globally downgrade the application libraries to satisfy the older Core API.

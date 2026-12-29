# validation-core

## Description

This repository contains shared code for Entur's validation platform and its APIs, published as
Java libraries. Most of it is schema and generated code; a few modules (`proto-utils`,
`exposed-utils`, `api-utils`, `kafka-utils`, `gcs-utils`, `sql-rule-engine`, `xpath-rule-engine`) are hand-written support libraries built
on top of the generated types.

## Modules

Several Gradle modules, each published as its own Maven artifact, sharing one version:

| Module | Proto package | Artifact | Contents |
|--------|---------------|----------|----------|
| [`http-model`](http-model) | `entur.http.v1` | `no.entur.validation:http-model` | `Failure`/`ProblemDetail`, the RFC 9457-style types used to document and render rpc failure responses. |
| [`validation-model`](validation-model) | `entur.validation.v1` | `no.entur.validation:validation-model` | The domain messages. |
| [`kittum-query-api`](kittum-query-api) | `entur.kittum.query.v1` | `no.entur.validation:kittum-query-api` | Kittum's read-only query API for runtime consumers such as misharum. The frontend-facing `entur.kittum.v1` API is owned by `entur/kittum`. |
| [`zagar-api`](zagar-api) | `entur.zagar.v1` | `no.entur.validation:zagar-api` | Zagar's gRPC/REST service definitions and their Request/Response messages. |
| [`ishum-api`](ishum-api) | `entur.ishum.v1` | `no.entur.validation:ishum-api` | Ishum's gRPC/REST service definitions and their Request/Response messages. |
| [`grpc-openapi-plugin`](grpc-openapi-plugin) | — (Gradle plugin `no.entur.validation.grpc-openapi`) | `no.entur.validation:grpc-openapi-plugin` | Two plugins; `no.entur.validation.openapi-permissions` adds [permissions](#documenting-permissions) to a service's specs. `grpc-openapi` is buf codegen plus the augmented OpenAPI spec (failure responses, examples, `ProblemDetail`, required and `minItems` on query parameters) for a gRPC module with `google.api.http` bindings. Used by this repo's API modules and published so a service that owns its own protos can apply it too. Runs `buf` and `protoc` from the PATH or mise, and otherwise fetches the versions pinned in the workspace's `.mise.toml` (buf checked against a pinned SHA-256), so a bare CI runner needs no setup. A separate included build, versioned and published with the rest. |
| [`proto-utils`](proto-utils) | — (hand-written, not proto-generated) | `no.entur.validation:proto-utils` | Domain-agnostic proto/HTTP plumbing (update masks, id checks, oneof serialization, timestamps, schema-registry sanitizing). See "Non-schema modules" below. |
| [`exposed-utils`](exposed-utils) | — (hand-written, not proto-generated) | `no.entur.validation:exposed-utils` | Persistence support for the Exposed SQL library (ETag concurrency, cursor paging) built on `proto-utils`. See "Non-schema modules" below. |
| [`api-utils`](api-utils) | — (hand-written, not proto-generated) | `no.entur.validation:api-utils` | Spring WebFlux/Security support (protobuf-JSON codecs, `ProblemDetail` error mapping, OpenAPI spec serving, content negotiation, audience-validation and method-security configuration) for services built on this schema. See "Non-schema modules" below. |
| [`kafka-utils`](kafka-utils) | — (hand-written, not proto-generated) | `no.entur.validation:kafka-utils` | Kafka tracing (the `X-Correlation-Id`/`ET-Client-Name` headers every validation service stamps on what it produces, and the `correlationId`/`clientName` MDC entries it logs with while processing a consumed record), dead-lettering (which listener failures are permanent, the `entur.validation.v1.DeadLetter` envelope they are published in, and the error handler that does it), SASL/client-property setup, log sanitizing, and schema-registry sanitizing for a message that is also a REST resource. See "Non-schema modules" below. |
| [`gcs-utils`](gcs-utils) | — (hand-written, not proto-generated) | `no.entur.validation:gcs-utils` | GCS URI parsing (`gs://bucket/object[#generation]` via `BlobId`) and generation-based polling (`readIfChanged`/`newest`/`listGenerations`) shared by validation-platform services. See "Non-schema modules" below. |
| [`sql-rule-engine`](sql-rule-engine) | — (hand-written, not proto-generated) | `no.entur.validation:sql-rule-engine` | Runs kittum SQL rules in DuckDB over local datalake snapshots, shared by misharum (validation) and kusu (testing drafts) so a rule behaves the same in both. See "Non-schema modules" below. |
| [`xpath-rule-engine`](xpath-rule-engine) | — (hand-written, not proto-generated) | `no.entur.validation:xpath-rule-engine` | Reads the XML files of a raw NeTEx dataset and runs kittum XPath rules on them, shared by misharum (validation) and kusu (testing drafts) so a rule behaves the same in both. See "Non-schema modules" below. |
| [`metrics-utils`](metrics-utils) | — (hand-written, not proto-generated) | `no.entur.validation:metrics-utils` | Micrometer metrics shared by validation-platform services: which validation-core version each runs. See "Non-schema modules" below. |

More packages (and modules) are expected as new APIs are added on top of the shared model.

## Obtain

```shell
git clone git@github.com:entur/validation-core.git
```

## Build

The build needs `buf` and `protoc`. Install them once with [mise](https://mise.jdx.dev), which
reads the pinned versions from [`.mise.toml`](.mise.toml):

```shell
brew install mise   # macOS; for other platforms see https://mise.jdx.dev/getting-started.html
mise trust          # allow this repo's .mise.toml
mise install        # installs buf, protoc, Java 25 and Gradle at the pinned versions
```

Then build:

```shell
mise exec -- ./gradlew clean build
```

This runs `buf generate` on all modules before compiling. Each module's jar also bundles its own `.proto` sources,
so a consumer that needs the raw schema  can get it from the same published artifact.

### Prerequisites

- Java 25
- Gradle (wrapper included)
- `buf` (the Buf CLI, from Buf Technologies) and `protoc` (the Protocol Buffers compiler, from
  Google) - both pinned in [`.mise.toml`](.mise.toml). Install them with mise as shown above:
  the build looks for `buf` in mise's shims directory (`~/.local/share/mise/shims`) first, and
  only falls back to whatever `buf` is on your `PATH`, which may not be the pinned version

### Schema changes

`.proto` files under `<module>/src/main/proto` are the source of truth. After editing one:

```shell
buf breaking --against 'https://github.com/entur/validation-core.git#branch=main'
./gradlew build
```

`./gradlew build` runs `buf format -w` on the whole workspace to format `.proto` files, then `buf
lint`, before generating anything.

## OpenAPI 3

Every module that defines an API also publishes an OpenAPI 3 contract generated from those bindings.
Model-only modules like `validation-model` declare no `rpc`s and so have no spec.

The specs live in [`specs/`](specs) at the repository root, one file per API:

| Step | Where |
|------|-------|
| Generated by | the `google-gnostic-openapi` plugin in `<module>/buf.gen.yaml`, during `buf generate` |
| Into | `<module>/build/generated/openapi/openapi.yaml` |
| Copied out to | `specs/<api>.yaml`, by that module's `copyOpenApiSpec` task |
| Shipped in the jar at | `openapi/<api>.yaml`, alongside the `.proto` sources |

On a PR that changes a spec, [`lint-api.yml`](.github/workflows/lint-api.yml) runs it through
Entur's API guidelines via `entur/gha-api`. Warnings are reported as annotations only; errors fail
the build. A finding there is a problem in the `.proto` file, since that is what the spec is
generated from.

### Running the API lint locally

`entur/gha-api` lints with Spectral against the ruleset pinned in [`lint.yml`](https://github.com/entur/gha-api/blob/main/.github/workflows/lint.yml)
(currently `entur/api-guidelines@v3.4.0`). To reproduce a CI failure locally:

```shell
npx @stoplight/spectral-cli lint specs/zagar.yaml \
  --ruleset https://raw.githubusercontent.com/entur/api-guidelines/refs/tags/v3.4.0/.spectral.yml
```

(Regenerate `specs/zagar.yaml` first (`./gradlew build`) if you've just changed a `.proto` file.)

These specs are generated, never hand-maintained, and are committed for one reason: so that a schema
change shows up in review as a diff of the HTTP contract it produces, next to the `.proto` change
that caused it.

### Adding a new API module

Copy the pattern from [`zagar-api`](zagar-api):

1. `include` the module in [`settings.gradle.kts`](settings.gradle.kts) and add its proto path to the
   root [`buf.yaml`](buf.yaml) workspace, with whatever lint exceptions that API needs.
2. Give it a `buf.gen.yaml` with the `protoc_builtin` java/kotlin plugins and the
   `google-gnostic-openapi` plugin, setting `title`, `version` and `description` for the new API.
3. Apply the `no.entur.validation.grpc-openapi` plugin (see [`grpc-openapi-plugin`](grpc-openapi-plugin))
   in its `build.gradle.kts` and configure `grpcOpenApiModule { specFileName = "<api>.yaml" }`, plus
   `importProtoDirs` for the workspace modules it imports (as in `zagar-api`). The plugin supplies
   `bufGenerate`, `copyOpenApiSpec` (writing `specs/<api>.yaml`) and the `processResources` wiring.
4. Add the new spec to the matrix in [`lint-api.yml`](.github/workflows/lint-api.yml) - the
   `gha-api` `path` input takes no globs, so each spec needs its own entry.
5. Commit the spec the first build produces, and add the module to the Modules table at the top.

### Documenting permissions

The specs in [`specs/`](specs) are base specs without permissions: which permission an operation
requires is decided by the service's code, which this repository can't see. A service adds
`x-entur-permissions` ([API guidelines 2.3.3](https://entur.github.io/api-guidelines/#233-documenting-permissions-for-partner-endpoints))
with the `no.entur.validation.openapi-permissions` plugin, published with
[`grpc-openapi-plugin`](grpc-openapi-plugin). The service needs `api-utils`, `kotlin-reflect` and
kotlinx-coroutines on its runtime classpath.

```kotlin
plugins {
    id("no.entur.validation.openapi-permissions") version "<validation-core version>"
}

openApiPermissions {
    basePackage = "no.entur.zagar"
    specs {
        register("zagar") {
            source = layout.buildDirectory.file("generated-openapi/zagar.yaml") // without permissions
            target = layout.projectDirectory.file("specs/zagar.yaml") // committed
        }
    }
}
```

Every build rewrites the targets. The permissions come from the controllers' annotations:

- `@PreAuthorize("hasPermission('validation-jobs', 'les')")`, on the method or its class, and `and`/`or`
  of such calls, need nothing more.
- `@PreAuthorize("@bean.method(authentication, #id, 'endre')")` takes them from
  `@EnturPermissions` (package `no.entur.api.openapi.permissions`) on `method`, where `{access}` stands
  for the literal passed for the parameter `access`:

  ```kotlin
  @EnturPermissions(EnturPermissionsValue("validation-rules:{access}"), description = "Or as the rule's owner.")
  fun forRule(authentication: Authentication, ruleUuid: UUID, access: String): Mono<Boolean>
  ```

- `@EnturPermissions` with a value on the controller method replaces what `@PreAuthorize` gives, for
  checks made in code. A `description` there replaces the other descriptions.

The build fails when an operation in a spec has no controller method, a route is in none of the specs,
an operation is in two specs or has two routes, or a permission can't be resolved. List an exception,
such as a public endpoint, in `exemptOperations` (`"GET /path"`); `GET /v3/api-docs` always is one.

A service that also applies `no.entur.validation.grpc-openapi` to its own `.proto` files gives this
plugin `augmentOpenApi`'s output as `source` and a file under `build/` as `target`, and points
`grpcOpenApiModule.specSource` at that file. The permissions plugin orders the two plugins' tasks: it runs after
`augmentOpenApi` and before `copyOpenApiSpec`.

## Non-schema modules

A few modules contain hand-written Kotlin instead of `.proto` files. They hold shared code that the
validation services would otherwise each write themselves.

| Module | Use it for | Key classes |
|--------|-----------|-------------|
| `proto-utils` | Working with protobuf messages in a REST API | `UpdateMaskSupport` (PATCH with `update_mask`), `IdentifierSupport` (body id must match path id), `OneofSerialization`, `ProtoTimestamps`, `SchemaRegistrySanitizer`, `ConflictException`/`ElementNotFoundException` |
| `exposed-utils` | Storing those messages in Postgres with the Exposed SQL library | `ConcurrencySupport` (ETag/`If-Match`), `PagingSupport` + `SortableProperties` (`order_by` and cursor paging), `PostgresEnumColumnType` |
| `api-utils` | Spring WebFlux REST services | Protobuf JSON codecs, `ApiExceptionHandler` (exceptions to `ProblemDetail`), `OpenApiController` (serves the spec), `AudienceValidationGuard`, `MethodSecurityConfig`, `@EnturPermissions` (see [Documenting permissions](#documenting-permissions)) |
| `kafka-utils` | Kafka producers and listeners | Tracing interceptors, dead-lettering, client config (`KafkaClientProperties`, `KafkaSasl`, `singleRecordContainerFactory`), `sanitizeForLog`, `RegistrySanitizedSchema` (see below) |
| `gcs-utils` | Reading and polling objects in Google Cloud Storage | `parseGcsUri`, `readIfChanged`/`newest`/`listGenerations`/`deletePrefix`, `GcsFile`, `asGenerationInstant` |
| `sql-rule-engine` | Running SQL rules over the datalake's Parquet | `SqlRuleEngine` (`withDatalake`, `contextsOf`), `SqlRuleOutcome`, `DatalakeSnapshot` |
| `xpath-rule-engine` | Running XPath rules over a dataset's XML files | `XPathRuleEngine` (`compile`, `parse`), `CompiledXPathRule`, `XPathCheck`, `XmlDatasetReader` |
| `metrics-utils` | Seeing in Prometheus which validation-core version a Spring service runs | `ValidationCoreMetrics` (auto-configured `validation_core_info` gauge) |

The others build on `proto-utils`, except `gcs-utils`, which builds on `kafka-utils` for log
sanitizing, and `sql-rule-engine` and `xpath-rule-engine`, which build on `validation-model` only. `api-utils` also uses
`http-model`, and `kafka-utils` uses `validation-model`.

### Wiring them into a service

- **`api-utils` registers its beans automatically.** Spring Boot discovers them through
  `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`.
  The service must still bundle an OpenAPI spec and set `entur.api.openapi.spec-location` to its
  classpath path, and configure accepted audiences in `entur.auth.apis` for every trusted issuer.
  When you add or remove a bean, update that file too; `AutoConfigurationImportsTest` fails if
  you forget.
- **The others have no Spring beans.** Call their functions directly, or for `kafka-utils`,
  register its classes on your Kafka setup as described below.

### kafka-utils

**Tracing** (`no.entur.kafka`): keeps one correlation id across every service a message passes
through.

- `TracingProducerInterceptor`: set it on each `KafkaTemplate` (`setProducerInterceptor`). It adds
  an `ET-Client-Name` header naming your service, and an `X-Correlation-Id` header taken from the
  MDC (or `"not set"`) when the record doesn't already have one.
- `TracingRecordInterceptor`: set it on each listener container factory (`setRecordInterceptor`).
  While your listener runs, it puts the incoming record's correlation id and sender in the MDC, so
  your logs and anything you produce carry the same id.

**Dead-lettering** (`no.entur.kafka.deadletter`): what happens when a listener fails.

- A failure is either **permanent** (retrying won't help, e.g. bytes that can't be decoded) or
  **transient** (e.g. the broker or schema registry is down, or a schema subject is missing when
  publishing). `FailureClassifier` decides which.
  It knows the common cases; add your service's own through its `overrides` and `causes`
  parameters.
- **Permanent:** `DeadLetterRecoverer` publishes the record to a dead-letter topic, wrapped in a
  `DeadLetter` message (from `validation-model`) that says where it came from and why it failed,
  and the offset is committed.
- **Transient:** the record is retried forever, with a growing delay up to a cap. If you don't
  give it a recoverer, permanent failures are also retried (`WithoutDeadLetterTopic.RETRY`) or
  logged and skipped (`LOG_AND_COMMIT`).
- `deadLetteringErrorHandler(...)` ties this together. To use it:
  - Create **one handler per listener container**. Don't share it, because it keeps retry state
    per partition.
  - Set the container's AckMode to `MANUAL_IMMEDIATE` (or `RECORD`).
  - Wrap your value deserializer in `RawValueRetainingDeserializer`, inside
    `ErrorHandlingDeserializer`. That way even a record that can't be decoded is dead-lettered
    with its original bytes.
  - Give `DeadLetterRecoverer` a `KafkaOperations<String, DeadLetter>` that uses Confluent's
    protobuf serializer and the `TracingProducerInterceptor`.
- If publishing the dead letter fails, the offset isn't committed, so the record is tried again.

**Client configuration** (`no.entur.kafka`): the properties every service sets up the same way.

- `KafkaClientProperties.common(...)` gives you bootstrap servers, security protocol and schema
  registry URL. Add your own consumer- or producer-specific properties on top.
- Pass it an `Authentication(user, password)` to also get SCRAM login for the broker and basic auth
  for the schema registry (built by `KafkaSasl`). Pass `null` for an unauthenticated local run.
- `singleRecordContainerFactory(...)` builds a listener container factory that handles one record
  at a time, with `MANUAL_IMMEDIATE` AckMode and the `TracingRecordInterceptor` already set.

**Other helpers:**

- `sanitizeForLog(value)` replaces control characters, so a value read off a Kafka record can't
  forge a log line.
- `RegistrySanitizedSchema` (`no.entur.kafka.schema`) is for a message that is both a Kafka record
  and a REST resource. It builds the schema with the REST-only annotations removed, because the
  schema registry has no subject for those imports. Your service still needs its own
  `KafkaProtobufSerializer` subclass that serializes against it.

**Runtime dependencies:** your service needs `io.confluent:kafka-schema-registry-client`,
`kafka-schema-serializer` and `kafka-protobuf-provider` at runtime. Any service that uses
Confluent's protobuf serializer (`kafka-protobuf-serializer`) already has them.

### sql-rule-engine

`SqlRuleEngine.withDatalake(...)` mounts the snapshots in a locked-down DuckDB connection, and
`run(rule)` inside it gives the rule's outcome. A verdict only carries over between services on the
same version of this module, so upgrade misharum and kusu together. It brings the DuckDB version with
it: don't declare `duckdb_jdbc` in the service. DuckDB's native library needs glibc, so the runtime
image can't be Alpine.

Each rule's query is limited to 30 seconds, or the `queryTimeoutSeconds` the engine is built with.
A rule that runs longer is `NotRun` with `timedOut` set, which tells it apart from one that can't run.

`overrides`, `query` and `run`'s `onRow` are for testing rules: running them on changed data,
exploring the snapshot, and getting every violating id.

### xpath-rule-engine

`XmlDatasetReader.forEachXmlFile` walks the XML files of a zipped or single-file dataset within size
limits, `XPathRuleEngine.parse` reads one into a tree, and `CompiledXPathRule.check` gives a rule's
verdict on it. Use all three: a file filter matches the name the reader gives a file, and an
expression matches only as `parse` builds the tree (without namespaces). As with `sql-rule-engine`,
upgrade misharum and kusu together.

### Building these modules

These notes are for working on this repo, not for using the libraries.

- `proto-utils`, `exposed-utils` and `api-utils` each have a small test-only `.proto` in
  `src/test/proto`. It is generated by the `entur.test-proto-module` plugin in `buildSrc` and is
  never published. Each is in the root `buf.yaml` with lighter lint and no breaking-change check.
  Some of these fixture files define the same messages (e.g. `Widget`). That duplication is on
  purpose, so no module depends on another module's tests.
- `exposed-utils`' tests start a real Postgres with Testcontainers, so they need Docker.
- They are released together with the rest; nothing extra is needed.

## Versioning and publishing

Publishing is manual and tag-triggered. To release, push a `v<major>.<minor>.<patch>` tag (e.g. `v0.1.0`)
at the commit on `main` you want released:

```bash
git tag v0.1.0
git push origin v0.1.0
```

That tag push triggers CD ([`.github/workflows/cd.yml`](.github/workflows/cd.yml)), which extracts
the version from the tag name and publishes all modules at that version to Entur's JFrog Artifactory
(`entur-release-standard`) via [`entur/gha-artifactory`](https://github.com/entur/gha-artifactory)'s
`maven-publish` action.

## Contact

Owned by **team-validering**. Reach the team on Slack at `#talk-validering`, or open an issue on
this repository.

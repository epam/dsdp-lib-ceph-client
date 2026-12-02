# AGENTS.md — ddm-ceph-client

> Global code style, Javadoc rules, environment config policy, Git conventions,
> and prohibited operations are defined in the Global CLAUDE.md.
> This file covers only what is specific to this library.

## Build & Test Commands

```shell
# Full build: compile + unit tests + SBOM generation
mvn verify

# Build without tests
mvn package -DskipTests

# Unit tests only
mvn test

# Run a single test class
mvn test -Dtest=CephServiceS3ImplTest

# Run a single test method
mvn test -Dtest=CephServiceS3ImplTest#readContentAsString

# There are no integration tests (no src/it/java). Do not add failsafe invocations.
# There is no Checkstyle plugin in pom.xml — do not run mvn checkstyle:check.
```

## Project Nature

This is a **library**, not a Spring Boot application:
- No `@SpringBootApplication` main class
- No `application.yaml` — configuration is entirely supplied by the consuming service
- No Spring auto-configuration (`spring.factories` / `AutoConfiguration`) — consumers must
  construct beans manually
- The `cyclonedx-maven-plugin` generates an SBOM (`target/bom-dt.*`) on the `compile` phase

## Architecture

**Single Maven module.** Java 21, parent: `spring-boot-starter-parent` (Spring Boot 4.1.x).

**Request flow:**

```
Consumer code
  → CephService (interface, in ceph.service)
    → CephServiceS3Impl (in ceph.service.impl)
      → S3Client (AWS SDK v2)
        → Ceph / S3 storage
```

**`CephS3Factory`** is the entry point for consumers. It receives `S3ConfigProperties` and
Spring Boot `SslBundles`, builds a configured `S3Client` (with `ApacheHttpClient` transport,
endpoint override, optional TLS via SSL bundle named `"aws-ceph"`), and returns a
`CephServiceS3Impl` instance.

**Non-obvious patterns:**
- `execute(Supplier<T>)` / `executeRunnable(Runnable)` — wraps every SDK call; any
  `RuntimeException` is caught and re-thrown as `CephCommunicationException`.
- `assertBucketExists(name)` — called before every public operation; throws
  `MisconfigurationException` if the bucket is absent from `listBuckets()`.
- Chunked deletion: `delete()` batches keys in groups of 100 (`CHUNK_SIZE`) to respect the
  S3 API limit.
- SHA-256 checksum handling: when `checksumSHA256` is present in `HeadObjectResponse`, the
  Base64-encoded value is decoded, hex-formatted with `HexFormat`, and merged into
  `userMetadata` under the key `"checksum"`.
- `getKeys(bucket, prefix)` uses a continuation-token loop for paginated listing.
- `@NewSpan` (micrometer-tracing) is placed on every public method of the `CephService`
  interface — **not** on the implementation.

**Package namespaces:**
- `integration.ceph` — the active, fully implemented namespace (legacy name reflecting Ceph origin).
- `integration.s3` — directory scaffolding only; **zero Java files** (planned refactoring).

## Code Style

### General
- Java 21; follow Google Java Style Guide
- Max line length: **120 characters**; indent with **2 spaces**
- Use `var` for local variables where the type is clear from context
- Prefer **constructor injection** (via `@RequiredArgsConstructor`) over field injection

### Lombok
Always use:
- `@Slf4j` — logger field
- `@RequiredArgsConstructor` — constructor injection
- `@Data` — value/config classes
- `@Builder` + `@AllArgsConstructor` + `@NoArgsConstructor` — model/DTO classes

### Imports
- **NEVER** use fully qualified names inline (e.g. `java.util.List` in code)
- Always add `import` statements and use short names
- Import order (as enforced by IntelliJ / Google style):
  1. `java.*`
  2. `javax.*` / `jakarta.*`
  3. Blank line
  4. Third-party libraries (alphabetical)
  5. Blank line
  6. Project-internal classes

### Naming Conventions
| Element | Convention |
|---|---|
| Classes / interfaces | `PascalCase` |
| Methods / variables | `camelCase` |
| Constants (`static final`) | `UPPER_SNAKE_CASE` |
| Packages | `lowercase` |
| Test methods | descriptive camelCase (e.g. `readContentAsString`, `getAsString_ioException_throwsCephCommunicationException`) |

### Javadoc Rules (CRITICAL)
- Use `/** */` for all classes, interfaces, public methods, and non-obvious fields
- Include `@param`, `@return`, `@throws` on every public method that has them
- Use `{@link}`, `{@code}`, `<p>` tags for clarity in complex Javadocs
- **Never** describe *what* a method does with `//` at the class/method level — that is
  Javadoc's job
- `//` inline comments are only for short clarifications *inside* method bodies

### Error Handling
- All AWS SDK calls must go through `execute()` or `executeRunnable()`; never call
  `S3Client` directly from a public method without wrapping
- Throw `MisconfigurationException` for configuration problems (missing bucket)
- Throw `CephCommunicationException` for any I/O or SDK runtime error
- `NoSuchKeyException` is the only SDK exception that is silently swallowed (returns
  `false` / `Optional.empty()`)

### Environment-Specific Configuration (CRITICAL)
- **Never** hardcode environment-specific values (URLs, bucket names, credentials) in
  Java code or `application.yaml` placeholders
- Use `${ENV_VAR}` (no `:default`), not `${ENV_VAR:some-default}`
- Leave `@ConfigurationProperties` fields `null`; let Spring fail fast if not provided
- Exception: `ClientProperties` has safe library defaults (`Protocol.HTTP`,
  `region = "us-east-1"`) which is acceptable for a client library

## Testing Conventions

- **Location:** `src/test/java/`, class name suffix `*Test.java`
- **Framework:** JUnit 5 + Mockito + AssertJ — no Spring context loaded
- `@ExtendWith(MockitoExtension.class)` on every test class
- Mock `S3Client` with `@Mock`; instantiate the impl manually in `@BeforeEach`:
  ```java
  cephServiceS3 = new CephServiceS3Impl(s3Client);
  ```
- Use `ArgumentCaptor` to verify exact request objects sent to the SDK
- Use `lenient()` only when a stub is intentionally shared across tests that may not all
  trigger it
- **Coverage exclusions** (Sonar): `model/`, `config/`, `factory/` packages are excluded
- No `@AfterEach` teardown required (Mockito resets mocks automatically)

## Git Conventions

Commit message format: `[TICKET-ID] Short imperative description`  
Examples from history: `[MDDABPD-3071] Migrate Spring Boot to 3.5.16`, `[MDDABPD-2946] File upload without loading into memory`

- Keep the first line under 72 characters
- Use imperative mood: "Add feature" not "Added feature"
- Never create git worktrees; work directly on the active branch

## CI/CD

Three Jenkins pipeline scripts at root delegate entirely to EDP shared library stages:
- `build.groovy` → `Build()`
- `code-review.groovy` → `CodeReview()`
- `create-release.groovy` → `CreateRelease()`

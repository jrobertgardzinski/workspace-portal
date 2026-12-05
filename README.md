# workspace-portal

The **PORTAL product**: meme gallery (`microservice-memes`), comments
(`microservice-comments`), the user's saved refs (`microservice-user-collections`
+ its own-origin UI), the account-deletion process manager
(`microservice-offboarding`) and the PNG→WebP encoder (`microservice-image`,
Python). Each sub-directory is a project of its own and, until
2026-11-06, was an independent git repository; all of them live in this one now, with
their history, next to the aggregator `pom.xml`, the compose file and the up/down scripts.

## Two protocols the portal owns

Closing an account is an orchestrated **saga**: `microservice-offboarding` commands each part,
waits for its confirmation, and gives up loudly if one never answers. Deleting a meme is a
**choreography** with no orchestrator at all — memes announces, comments drops the thread and
announces what went, collections drops every reference to both — and nothing confirms, nothing
compensates, and a hop that gives up leaves dead rows the UI renders honestly.

Both are built the same way, and the way is the point: a shared vocabulary library
(`account-closure`, `meme-deletion`) holding the message names, the parsed messages and the
contract every participant is held to; a thin `<service>_<protocol>` module per service holding
what that service DECIDES; the adapter next door holding only the wire. Both run end to end,
without a broker or a database, in `portal-specs` — one world, two buses — against the features
in `specs/`.

Both subjects are stated a second time in `specs-2/`, run by `account-closure-2/` — and from the
other side: what would have to be true of letting go of somebody's content BEFORE either of those
two shapes was chosen. That runner reaches no higher than `*-domain` and `*-usecase`, so it borrows
nobody's orchestration and has to name what it stands in for. The two runners are not alternatives;
`specs-2/README.md` says what each one answers.

The portal runs on the **shared kernel** — identity, mail chain, stub IdP,
notification channels and every shared library — which lives in the sibling
workspace `../shared` (repo `workspace-shared`) and is consumed through `~/.m2`
and the included `docker-compose.identity.yml`.

```bash
./infra-up.sh          # shared kernel install + portal jars + the SYSTEM up (identity + portal)
./infra-up.sh --observability   # ...plus Prometheus/Grafana/Loki/Tempo and the OTel agent in every JVM
./memes-up.sh          # just the memes world (gallery + comments + identity); --observability works here too
./infra-down.sh        # stop; -v drops the volumes
../shared/infra-smoke.sh   # full-stack proof over the whole stack
```

Contexts: the system is the default; observability is a compose profile (`--observability` on the
up-scripts, or `docker compose --profile observability up -d` plus
`OTEL_JAVA_TOOL_OPTIONS=-javaagent:/otel/opentelemetry-javaagent.jar` for tracing). Without the
profile no JVM carries the agent — there is no Tempo to send spans to.

One service from the IDE, the rest in Docker — no image rebuild for a one-line change:

```bash
./dev-swap.sh memes          # stops the container, prints the env to paste into the Run Configuration
./dev-swap.sh run memes      # ...or runs the jar from target/ right here
./dev-swap.sh back memes     # the container again (stop your IDE process first — same port)
```

The env files live in `dev/local/` (same variable names as the compose environment); the
compose files publish the internal wiring for this — databases on 5434–5437, MinIO 9000, the
encoder 8087, Kafka's host listener 29092. Services dial each other via
`host.docker.internal:<published port>` (with a `host-gateway` mapping for native Linux/CI), so a
client cannot tell whether the service it calls lives in Docker or in the IDE.

Build order: `(cd ../shared && ./mvnw install)` → `./mvnw clean install` here.
JDK 25, wrapper pinned to Maven 3.9.9.

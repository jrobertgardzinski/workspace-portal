# The portal on Kubernetes (k3s/k3d) — dev-parity manifests

Kustomize manifests for the whole portal product **plus the minimal identity
core it cannot live without**: security, email, the stub IdP, Kafka (single-node
KRaft, whose `postStart` hook gives the mail DLQ ledger its compaction on every
pod start — it was a one-shot Job until 2026-07-29, which meant the guarantee
lasted until the broker was first rescheduled), security's Postgres and Mailpit. Everything in one `portal` namespace —
the k8s mirror of the single compose project. Validated end to end on a local
k3d cluster (all pods Ready; registration → Mailpit → verify → authenticate →
upload → comment → favourite → account-deletion saga, all green).

```
k8s/
├── base/                 # one file per component: Deployment+Service (+PVC)
│   ├── kustomization.yaml
│   └── ...
└── overlays/
    └── dev/              # local k3d: dev Secrets, imagePullPolicy Never
        └── kustomization.yaml
```

## Bring it up on k3d

```bash
# 1. images — compose builds them (project name "security"):
./infra-up.sh            # or: docker compose build

# 2. cluster with the Traefik loadbalancer published on host port 9080
k3d cluster create portal-dev --port 9080:80@loadbalancer

# 3. hand the locally built images to the cluster (nothing is pulled — the
#    dev overlay pins imagePullPolicy: Never)
k3d image import -c portal-dev \
  security-security:latest security-email:latest security-idp:latest \
  security-memes:latest security-comments:latest \
  security-user-collections:latest security-portal-ui:latest \
  security-offboarding:latest security-image-encoder:latest \
  postgres:18-alpine bitnamilegacy/minio:2025.7.23-debian-12-r5 \
  apache/kafka:4.3.1 axllent/mailpit:latest

# 4. apply — ALWAYS through the overlay (the base has no Secrets)
kubectl apply -k k8s/overlays/dev
kubectl -n portal get pods -w     # ~2 min until everything is Ready

# tear-down when done looking
k3d cluster delete portal-dev
```

Early restarts of the JVM pods while Postgres/Kafka come up are normal — k8s
has no `depends_on`; the probes gate traffic and the restarts converge.

## Who answers where

One address: **http://portal.localhost:9080** (Ingress on Traefik, k3s' default
class; `*.localhost` resolves to 127.0.0.1 in browsers and on systemd-resolved
machines). It leads to `portal-ui`, which serves the page and routes `/api`:

| Path                                  | Service          |
|---------------------------------------|------------------|
| `/`                                   | the page itself  |
| `/api/memes`, `/api/admin/purge-policy` | memes          |
| `/api/memes/{id}/comments`            | comments         |
| `/api/collections`                    | user-collections |
| sign-in, account, sessions, oauth     | security         |

Everything else is cluster-internal on its compose port (memes 8083, comments
8085, security 8080, image-encoder 8087,
user-collections 8092, offboarding 8094, MinIO 9000, Kafka 9092, Mailpit
8025/1025, each Postgres 5432). Peek at internals with a port-forward, e.g.:

```bash
# host port 8026 on purpose (same example as base/mailpit.yaml): when the
# compose stack runs on this machine, IT already owns host port 8025
kubectl -n portal port-forward svc/mailpit 8026:8025   # the "inbox" UI
kubectl -n portal port-forward svc/user-collections 8092:8092
```

## Secrets

Dev values are **generated in the overlay** (`overlays/dev/kustomization.yaml`)
with the same plaintext defaults compose uses: `secret` (all Postgres),
`memes`/`supersecret` (MinIO), `local-dev-key` (mail API), `demo-secret` (IdP
client). Acceptable for a throwaway local cluster only — a hosted overlay
(HOSTING-K3S.md) must bring SealedSecrets/ExternalSecrets instead of literals.

## What the single address settles

- **No addresses in the page.** It calls `/api` on whatever host served it, so one
  image runs in compose, here and on a hosted domain.
- **No CORS for the portal.** The page and the backend share an origin, and the
  gateway drops the `Origin` header, so no service needs to be told the host name.
  (security keeps its CORS list for the F1 game.)
- **Who is calling.** Behind Traefik and the gateway every visitor would reach
  security from one address. `SECURITY_TRUSTED_PROXIES` (`base/security.yaml`) names
  the pod network, so the real client is read from `X-Forwarded-For`. A cluster with
  another pod CIDR has to change it.
- **The sign-in cookie of a social login** is scoped to `/api/oauth`
  (`SECURITY_OAUTH_COOKIE_PATH`), the path the browser sees.

## Probes — readiness and liveness are different questions

- **offboarding** and **user-collections**: **readiness on `/health`** (503
  when a loop stops completing passes — broker or database away; the pod
  leaves traffic/gating and comes back when the dependency does) and
  **liveness on `/alive`** (503 only when a loop thread died or stopped being
  scheduled past `*_ALIVE_STALL_SEC` — code default 240s, set explicitly to
  240s in both manifests, and floored at 183s by each service itself (the
  worst legal iteration sums to 146s of Kafka, JDBC and backoff clocks, plus
  a 25% margin) — the one failure a
  restart actually cures). Liveness used to hit `/health` too, which
  restart-looped these pods whenever their Postgres was down; a dead loop
  still gets bounced, an outage no longer does. Exactly what those
  endpoints were built for.
- **memes/comments** (Spring Boot): `/actuator/health/{liveness,readiness}` —
  auto-enabled when Spring detects Kubernetes.
- **security** (Micronaut): `/health/{readiness,liveness}` — readiness carries
  `OffboardingListenerHealth`, so a halted outcome listener (which is what
  `stopOnExhaustedRetry` produces) stops traffic instead of restarting the pod.
  All three probes pointed at the bare `/health` until 2026-07-29, which wired
  the database and Kafka's cluster check to a RESTART; **email** (Quarkus):
  `/q/health/{started,ready,live}` — the image carries `quarkus-smallrye-health`,
  and with it the state of every messaging channel, so this service's whole job
  (a Kafka channel that can stop while the port stays open) is probeable. This
  line said "TCP only, the image ships no health extension" until 2026-07-29;
  the probes had been HTTP since 82c26bd and compose has always GET-ed
  `/q/health/ready`; Python stubs: TCP or `/health`.
- JVMs get a generous `startupProbe` (36 × 5s = up to 3 min) instead of huge
  initialDelays.

## Env pins the deployment must respect

- **memes**: never set `SPRING_DATASOURCE_HIKARI_AUTO_COMMIT=false`. The
  repo pins autocommit in a test that does not see env overrides, and the
  after-commit sweeps on the DB blob store rely on the connection's
  autocommit being restored — an env override would silently break them
  in production while every test stays green.
- **memes**: `MEMES_DECODE_CONCURRENCY` (default 3) caps concurrent image
  decodes; the memory limit in `base/memes.yaml` is sized for 3 × ~256 MB
  worst-case decodes — raise them together or not at all.

## Deliberately missing vs compose

- **Observability** (Prometheus, Grafana, Tempo, Loki, Promtail, exporters) —
  a future overlay of its own. **It owes a debt now**: since ADR 0007 the saga's
  worst failure is SILENT — a lost closure command leaves a leaver's content
  hidden but not erased, and nothing throws, nothing goes red, a query just
  returns fewer rows for ever. The only thing that surfaces it is the
  `ErasureBacklogStuck` rule in `../../shared/observability/alert-rules.yml`
  (with `OffboardingSagaCompensated` and `SagaRecordsDropped` beside it). Those
  rules exist in the compose stack ONLY. Whoever builds this overlay: the gauges
  are already exported by all three participants (`*_erasure_backlog`) — bring
  the rules with the Prometheus, or the deployed portal runs the one failure
  mode it cannot notice.
- **OTel javaagent** — compose attaches it via `JAVA_TOOL_OPTIONS`; here there
  is no Tempo to export to, so no `JAVA_TOOL_OPTIONS` is set at all (a
  `-javaagent` pointing at a missing jar would abort every JVM).
- **sms / push stubs** — register/verify/authenticate and the deletion saga
  never touch them; SMS only carries MFA-SMS codes and no fresh-cluster account
  has that factor enrolled. `SECURITY_SMS_URL` is omitted accordingly
  (see `base/security.yaml`).
- **Browser-side social login** — the stub IdP runs (server-side token/userinfo
  calls work) but its `/authorize` form has no Ingress in this scope.
- **Resources**: modest requests (~2.9 GiB total) and memory limits
  (~7.3 GiB total — memes alone carries 1.5 GiB for its 3-decode burst
  budget) per HOSTING-K3S.md's small-node budget; CPU limits are omitted on
  purpose — throttling JVM startup only makes probes lie.
- **Images**: local compose tags (`security-*:latest`) + `imagePullPolicy:
  Never` in the dev overlay; the hosted setup swaps these for GHCR-pushed tags.

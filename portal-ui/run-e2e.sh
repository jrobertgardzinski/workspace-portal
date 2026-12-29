#!/bin/bash
# The portal driven through a real browser, end to end — and END TO END means it: the scenarios run
# against the REAL portal stack (docker compose), where security keeps its state in Postgres,
# mails travel the outbox -> Kafka -> microservice-email -> SMTP road into Mailpit, the
# account-deletion saga is carried by offboarding, and memes/comments/collections purge their
# content and confirm it for real.
#
# It used to boot four jars with in-memory stores and no broker. That made the identity half
# quick to test and the saga half impossible — security's `test` environment has no outbox
# publisher at all (@Requires(notEnv = "test")), so nothing ever reached a broker and a deleted
# account merely locked. An end-to-end missing a member proves nothing about the member it
# skipped (the owner, 2026-07-20: „chujowo robić e2e bez jakiegoś członu").
#
# The stack is started here when it is not already up; KEEP_STACK=1 leaves it running afterwards
# (the fast loop while writing scenarios), otherwise this takes it back down.
set -euo pipefail
cd "$(dirname "$0")"

PORTAL_URL=${PORTAL_URL:-http://localhost:8000}
MAILPIT_URL=${MAILPIT_URL:-http://localhost:8025}

started_here=0
if ! curl -sf "$PORTAL_URL/api/memes/hot" >/dev/null 2>&1; then
    echo "== the portal stack is not up — starting it (jars build on the host first)"
    (cd .. && ./infra-up.sh)
    started_here=1
fi

cleanup() {
    if [ "$started_here" = 1 ] && [ "${KEEP_STACK:-0}" != 1 ]; then
        echo "== taking the stack back down (KEEP_STACK=1 leaves it running)"
        (cd .. && ./infra-down.sh) || true
    fi
}
trap cleanup EXIT

# through the gateway, one public read per part; favourites have none, so a 401 is their "alive"
echo "== waiting for every part of the portal"
for probe in "200 $PORTAL_URL/" "200 $PORTAL_URL/api/memes/hot" \
             "200 $PORTAL_URL/api/memes/warmup/comments" "200 $PORTAL_URL/api/oauth/providers" \
             "401 $PORTAL_URL/api/collections/favourites/items" "200 $MAILPIT_URL/api/v1/info"; do
    read -r expected url <<<"$probe"
    for i in $(seq 1 90); do
        [ "$(curl -s -o /dev/null -w '%{http_code}' "$url")" = "$expected" ] && break
        [ "$i" = 90 ] && { echo "FAIL: $url did not answer $expected"; exit 1; }
        sleep 2
    done
done

# A clean slate for the brute-force ledger before the suite — GLOBALLY, every block and rejection
# on the stack, the same dev-stack-only side effect the saga scripts take.
#
# Scenarios here mistype passwords ON PURPOSE, and blocks are placed on the SOURCE, which every
# scenario shares on a CI runner. Since failures are counted per (source, account), one scenario's
# deliberate mistakes no longer bleed into the next — but a block already placed by an earlier run
# against this same stack would still be waiting, so the suite starts from zero rather than from
# whatever the previous run left behind.
docker compose -p security exec -T postgres psql -q -U postgres -d security \
    -c "DELETE FROM authentication_blocks; DELETE FROM rejected_authentications;" >/dev/null 2>&1 || true

echo "== driving the portal through the browser"
PORTAL_URL="$PORTAL_URL" MAILPIT_URL="$MAILPIT_URL" npx cucumber-js --config e2e/cucumber.mjs

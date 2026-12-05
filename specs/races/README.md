# specs/races — every order the transport allows, and what came of each

A `.feature` file next door says what the portal does. A file in here says what the portal does
**on every other order of the same events** — and, where the answer is more than one thing, how
many things it is.

## Why the level exists

Both of the portal's protocols are tested by draining a queue to a fixed point, one message at a
time, in the order the list happened to hold them. That is one schedule. Production has no such
order: the saga's commands are keyed by the leaver, the cascade's announcements by the meme, three
participants and an orchestrator are four independent consumer groups, and the broker may hand any
record over twice. Every promise next door has only ever been proven under the one schedule the
loop produced.

The runner (`portal-specs`, package `races`) keeps one queue per *(topic, partition key, consumer
group)* — which is what a broker actually serialises — and walks the tree of what could happen
next. `Scheduler.FIFO` is the old loop, named; the explorer is every other answer.

## What a file here is

One per seed. Each records the **distinct end states** of that situation and whether every law
held. It does **not** record how many schedules there were or which one led where — those change
whenever the search changes, and a file that churns is a file nobody reads. The working copy with
counts and example schedules is written to `portal-specs/target/races/*.detail` on every run.

**A diff here is a decision.** A new end state means the portal can now finish a situation in a way
it could not finish before. Somebody has to read it and write the sentence saying whether that is
all right — or fix it. Re-approve with `-Draces.approve=true`, after reading the difference.

## Laws, which are not scenarios

A scenario asserts at the end of one schedule. A law is asked after **every step of every**
schedule, and a law that breaks comes with the schedule that breaks it:

| law | what breaking it would mean |
|---|---|
| nobody is left pointing at something that is gone | a saved reference outliving the thing it names — asked once the wire is quiet, because between a deletion and its cascade the pointer IS there, and that is the trade the portal made on purpose |
| no row is created by either protocol | a compensation and an erasure disagreeing about what a row is |
| the case is closed and nothing is still reserved | content nobody can see and nothing will ever free: the only two things that take a mark off are both past |
| the portal decides once | two different verdicts for one closure — the once-latch slipped |
| purged means the portal holds nothing of them | a person who asked to be forgotten and, on some order of the same events, was not |
| no thread outlives the meme it hangs under | the cascade lost, on some order |
| a part never confirms more than it is holding | a number leaving the portal that was never true — asked where the word is WRITTEN, not where the outbox sends it, because those are two different moments on purpose |
| a part that has spoken is holding what it spoke about | the mark and the word about it came apart: a saga waiting for a confirmation that will never come, or walking on towards an erasure with nothing reserved to erase |

## The failure axis

A seed may also allow one unit of work not to commit (`wherePartsMayFail`). Two endings then join
the tree at every step whose consumer works inside a transaction — the two participants that owe the
orchestrator a confirmation, the cascade's comments hop, and the orchestrator itself (its sweeper's
tick included):

- **it rolls back.** The record goes back to the head of its lane: a consumer that did not commit did
  not move its offset either, and the broker still owes it that record. A failed delivery is not a
  lost one, for the same reason a part that is down does not lose its messages;
- **it commits and the process dies before the outbox is sent.** The rows are written, the word is
  committed and unsent, and the relay may come round at any moment. The relay is always available
  and never compulsory, so what the search asks is whether the portal survives every DELAY of it.
  A state carries a `held in the outbox:` line while the outbox is holding something, because an
  outbox row is a row.

One kind of producer, because since 2026-11-28 the estate has one: every transactional consumer
writes its records to an **outbox table** inside the transaction, so a death after the commit leaves a
row for the republisher and the relay is what sends it. Until that day there were two — the
orchestrator's loop and its sweeper sent straight to the broker and marked the saga once the send was
proven, so a death after the commit **lost** their records and the recovery was the next sweep
re-issuing them; the end states where nobody was ever told came from that, and went with it.

**The request that opens a case** is a record on its own lane wherever a seed asks for it
(`whereTheRequestIsARecord`), so the transaction that opens a saga can fail like any other and the
opening can land anywhere. It is opt-in and not the default, which is a cost decision rather than an
oversight: on a lane, the clock can tick before the request arrives, and a seed with a held
participant then ends in one state per way of spending its patience — none of them a decision the
portal made.

**Reading an end state where nobody was told.** A state with no verdict and rows still reserved means
the seed's sweep budget ran out before the case could decide. The deployed sweeper has no budget: it
ticks for ever, re-commanding and finally giving up. What the state records is that nothing but a
sweep can get the case out of there.

What the axis leaves alone: collections on both protocols (it has no transaction to share). One
failure the axis refuses to stage is the word leaving a transaction that then rolled back — the
outbox makes it impossible, and a layer that stages what its own design prevents measures its own
staging. It is staged in exactly one place, a test that asserts a law breaks there, so that "every
law held" is a sentence with evidence behind it.

## What this level cannot decide

Three different things travel under the word "race", and only the first is answerable here:

| kind | example | where it belongs |
|---|---|---|
| **order** — two records, no guarantee which is first | the cascade reaching a hop before or after the saga's erase | here |
| **the row** — two transactions writing one row | two first casts of one vote losing the `MERGE` | a JDBC test per service, as `VoteUpsertTest` does it |
| **the consumer** — rebalances, offsets, two pods | two sweepers selecting the same overdue saga | the consumer-loop tests and `e2e/` |

And the honest limit of the first: this proves what the PORTAL's decisions do under every order the
model allows. It does not prove that Kafka's ordering is what the model says, and it never will —
that is what the pacts and `e2e/` are for.

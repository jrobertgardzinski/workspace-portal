import { After, Given, When, Then } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

// ---------------------------------------------------------------------------------------------
// The undeletable account (@undeletable-account) changes security's database: a trigger there
// refuses to delete one account. So these steps shell out to docker compose in the workspace
// root, as the outage steps do, and the feature never runs in the default suite (cucumber.mjs
// tags it out). Only ../e2e-saga-outage.sh stages it, and the After hook below ALWAYS removes
// the trigger, green run or red.
//
// The steps this feature shares with the others live where they were first needed: the Given,
// the request and the three disappearances in account-deletion.steps.mjs, the hand-back in
// participant-outage.steps.mjs.
// ---------------------------------------------------------------------------------------------

const run = promisify(execFile);
const WORKSPACE = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');

/** Runs SQL in security's database and answers what its last statement printed. */
async function inSecuritysDatabase(sql) {
  const { stdout } = await run('docker', ['compose', 'exec', '-T', 'postgres',
    'psql', '-X', '-q', '-At', '-v', 'ON_ERROR_STOP=1', '-U', 'postgres', '-d', 'security', '-c', sql],
  { cwd: WORKSPACE, timeout: 90_000 });   // dropping the trigger waits for a deletion it holds
  return stdout.trim();
}

/**
 * GUARD, the same one the outage steps have: this step changes real infrastructure, so it runs
 * only where the outage runner (../e2e-saga-outage.sh) marked the run with E2E_OUTAGE_PROFILE=1.
 * Without the marker it refuses loudly BEFORE touching the database.
 */
function assertOutageRun(stepName) {
  if (process.env.E2E_OUTAGE_PROFILE !== '1') {
    throw new Error(
      `"${stepName}" changes security's database and may only run under `
      + '../e2e-saga-outage.sh (which exports E2E_OUTAGE_PROFILE=1). Running in the default '
      + 'suite? Then a feature is using this step without the @undeletable-account tag.');
  }
}

const TRIGGER = 'e2e_refuse_account_deletion';

/**
 * How long the deletion hangs before it fails. Security tries to delete the account only when
 * everything is hidden, so the content stays hidden at least this long: the three checks that it
 * IS hidden take about a second and cannot be overtaken by the restore.
 */
const HOLD_SECONDS = 30;

/**
 * The trigger that holds and then refuses the deletion of ONE account, and the number of accounts
 * it guards. Only the DELETE is refused: unlocking the account is an UPDATE, so security can still
 * keep it.
 */
function refuseToDelete(email) {
  // quoted into SQL below, so only an address this harness made itself (world.provisionAccount)
  assert.match(email, /^[a-z0-9.@-]+$/, `not an address this harness made: ${email}`);
  return `
    CREATE OR REPLACE FUNCTION ${TRIGGER}() RETURNS trigger LANGUAGE plpgsql AS $$
    BEGIN
        PERFORM pg_sleep(${HOLD_SECONDS});
        RAISE EXCEPTION 'e2e: the deletion of this account is refused on purpose';
    END
    $$;
    DROP TRIGGER IF EXISTS ${TRIGGER} ON users;
    CREATE TRIGGER ${TRIGGER} BEFORE DELETE ON users
        FOR EACH ROW WHEN (OLD.email = '${email}')
        EXECUTE FUNCTION ${TRIGGER}();
    SELECT count(*) FROM users WHERE email = '${email}';`;
}

const ALLOW_DELETING_AGAIN = `
    DROP TRIGGER IF EXISTS ${TRIGGER} ON users;
    DROP FUNCTION IF EXISTS ${TRIGGER}();`;

// ---------------------------------------------------------------------------------------------
// Given — the fault. ("a signed-in user with a meme, a comment and a favourite" comes first: the
// trigger names the leaver's address.)
// ---------------------------------------------------------------------------------------------

Given('their account cannot be deleted', async function () {
  assertOutageRun('their account cannot be deleted');   // refuse before touching the database
  this.deletionRefused = true;   // the After hook removes the trigger unconditionally
  const guarded = await inSecuritysDatabase(refuseToDelete(this.leaver.email));
  // prove the fault is real: a trigger that matches no account would refuse nothing
  assert.equal(guarded, '1', `the trigger guards ${guarded} account(s) instead of the leaver's one`);
});

// ---------------------------------------------------------------------------------------------
// When — the verdict. ("the user asks for their account to be deleted" is the happy path's step,
// and so are the three disappearances after it: up to here this IS the happy path.)
// ---------------------------------------------------------------------------------------------

/**
 * Watched through the MAILBOX, like the outage's verdict: the apology is committed in the same
 * transaction that unlocks the account, so its arrival IS the verdict.
 *
 * It comes when the hold is over, and has two minutes to arrive. The portal's own capitulation
 * takes about eight minutes and security's safety net twelve, so an apology this early can only
 * be security's answer to "everything is hidden".
 */
When('the portal gives up on deleting the account', { timeout: 200_000 }, async function () {
  this.apologyMail = await this.eventually(
    () => this.newestMail(this.leaver.email, { matching: /could not delete your account/i }),
    { timeoutMs: 120_000, everyMs: 5_000 });
});

// ---------------------------------------------------------------------------------------------
// Then — everything is back. (The sign-in, the mail and the meme are the outage's steps.) The
// content was seen hidden a moment ago, so these wait for the restore to travel the broker.
// ---------------------------------------------------------------------------------------------

Then('their comment is back in the thread', async function () {
  await this.eventually(async () => {
    const thread = await this.commentsUnder(this.othersMemeId);
    assert.ok(thread.some((c) => c.text === this.commentText),
      'the comment is not back in the thread');
  });
});

Then('their favourite is back on their list', async function () {
  // the token of the sign-in that proved the hand-back
  await this.eventually(async () => {
    const items = await this.favourites(this.leaverToken);
    assert.ok(items.some((ref) => ref.itemType === 'meme' && ref.itemId === this.othersMemeId),
      'the favourite is not back on the list');
  });
});

// ---------------------------------------------------------------------------------------------
// After — the database is repaired NO MATTER WHAT, then the leftover account is folded up.
// Defined after support/world.mjs's After, so cucumber runs this one FIRST (LIFO): the trigger
// is gone before any farewell asks for a deletion that has to succeed.
// ---------------------------------------------------------------------------------------------

After({ tags: '@undeletable-account', timeout: 180_000 }, async function () {
  if (this.deletionRefused) {
    await inSecuritysDatabase(ALLOW_DELETING_AGAIN);
    this.deletionRefused = false;
  }
  // best-effort hygiene, as after the outage: the leaver of a PASSED run still exists, so ask
  // for the deletion again now that it can succeed
  try {
    const token = await this.signIn(this.leaver);
    await this.requestAccountDeletion(this.leaver, token);
  } catch {
    // already gone, still pending, or the stack is having a day — cleanup stays silent
  }
});

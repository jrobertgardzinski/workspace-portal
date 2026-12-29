import { After, Given, Then } from '@cucumber/cucumber';
import { expect } from 'playwright/test';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import { API } from '../support/world.mjs';

const compose = (...args) => promisify(execFile)('docker', ['compose', '-p', 'security', ...args]);

/** Each part: its container, and a public address that answers `alive` when it is up. */
const PARTS = {
  comments: { container: 'comments', probe: `${API}/memes/warmup/comments`, alive: 200 },
  favourites: { container: 'user-collections', probe: `${API}/collections/favourites/items`, alive: 401 },
};

const status = async (part) => (await fetch(PARTS[part].probe)).status;

Given(/^the (comments|favourites) are down$/, async function (part) {
  this.stopped = part;
  await compose('stop', PARTS[part].container);
  // the gateway itself must say so, or the scenario would prove nothing
  await this.eventually(async () => expect(await status(part)).toBeGreaterThanOrEqual(502));
});

Then('the page says the comments are unavailable', async function () {
  await expect(this.page.getByText(/comments are unavailable right now/i)).toBeVisible();
});

Then('the page says the favourites could not be reached', async function () {
  await expect(this.page.getByText(/could not reach the favourites service/i)).toBeVisible();
});

After({ tags: '@microservices', timeout: 180_000 }, async function () {
  if (!this.stopped) return;
  const part = this.stopped;
  await compose('start', PARTS[part].container);
  await this.eventually(async () => expect(await status(part)).toBe(PARTS[part].alive),
    { timeoutMs: 150_000, everyMs: 1_000 });
  this.stopped = undefined;
});

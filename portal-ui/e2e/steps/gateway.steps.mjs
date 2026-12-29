import { Then, When } from '@cucumber/cucumber';
import { expect } from 'playwright/test';
import http from 'node:http';
import { PORTAL } from '../support/world.mjs';

// not fetch: it tidies the dots out of a path before sending it
When('somebody asks the portal for {string}', async function (path) {
  const { hostname, port } = new URL(PORTAL);
  this.answer = await new Promise((resolve, reject) => {
    http.get({ hostname, port, path }, (response) => {
      response.resume();
      resolve(response.statusCode);
    }).on('error', reject);
  });
});

Then('the answer is {int}', function (status) {
  expect(this.answer).toBe(status);
});

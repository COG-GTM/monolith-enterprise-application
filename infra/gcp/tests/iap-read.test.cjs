const { deepEqual, rejects } = require('node:assert/strict');
const { test } = require('node:test');
const { signedInRead } = require('../synthetics/iap-read/read');

const endpoint = 'https://snowman.example.org/app/info';
const audience = '123456789012-fixture.apps.googleusercontent.com';

function mockRequests(apiResponse, metadataResponse = new Response('fixture-token')) {
  return async (url, options) => {
    if (url instanceof URL) {
      deepEqual(url.origin, 'http://metadata.google.internal');
      deepEqual(url.pathname, '/computeMetadata/v1/instance/service-accounts/default/identity');
      deepEqual(url.searchParams.get('audience'), audience);
      deepEqual(options.headers, { 'Metadata-Flavor': 'Google' });
      return metadataResponse;
    }
    deepEqual(url, endpoint);
    deepEqual(options.method, 'GET');
    deepEqual(options.redirect, 'manual');
    deepEqual(options.headers.Authorization, 'Bearer fixture-token');
    return apiResponse;
  };
}

test('reads app info using a token minted for the IAP OAuth client', async () => {
  await signedInRead(endpoint, audience, mockRequests(Response.json({ id: 1, version: '1' })));
});

test('fails on IAP redirects and denials and on backend failure', async () => {
  for (const status of [302, 401, 403, 503]) {
    await rejects(
      signedInRead(endpoint, audience, mockRequests(new Response(null, { status }))),
      new RegExp(`^Error: Protected API returned HTTP ${status}$`),
    );
  }
});

test('fails when a successful response is not app info', async () => {
  await rejects(
    signedInRead(endpoint, audience, mockRequests(new Response('<html>Sign in</html>'))),
    /Protected API did not return application info/,
  );
});

test('fails without making the API call if token minting fails', async () => {
  await rejects(
    signedInRead(endpoint, audience, mockRequests(undefined, new Response(null, { status: 500 }))),
    /Probe identity endpoint returned HTTP 500/,
  );
});

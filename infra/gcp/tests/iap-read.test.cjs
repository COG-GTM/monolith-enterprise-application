const { deepEqual, equal, rejects } = require('node:assert/strict');
const { createRequire } = require('node:module');
const { test } = require('node:test');
const { signedInRead } = require('../synthetics/iap-read/read');

const endpoint = 'https://snowman.example.org/app/info';
const audience = '123456789012-fixture.apps.googleusercontent.com';

function mockRequests(apiResponse, metadataResponse = new Response('fixture-token'), apiEndpoint = endpoint) {
  return async (url, options) => {
    if (url instanceof URL) {
      deepEqual(url.origin, 'http://metadata.google.internal');
      deepEqual(url.pathname, '/computeMetadata/v1/instance/service-accounts/default/identity');
      deepEqual(url.searchParams.get('audience'), audience);
      deepEqual(options.headers, { 'Metadata-Flavor': 'Google' });
      return metadataResponse;
    }
    deepEqual(url, apiEndpoint);
    deepEqual(options.method, 'GET');
    deepEqual(options.redirect, 'manual');
    deepEqual(options.headers.Authorization, 'Bearer fixture-token');
    return apiResponse;
  };
}

test('reads app info using a token minted for the IAP OAuth client', async () => {
  await signedInRead(endpoint, audience, mockRequests(Response.json({ id: 1, version: '1' })));
});

test('reads app info when the version is null', async () => {
  await signedInRead(endpoint, audience, mockRequests(Response.json({ id: 1, version: null })));
});

test('fails on IAP redirects and denials and on backend failure', async () => {
  for (const status of [302, 401, 403, 429, 503]) {
    await rejects(
      signedInRead(endpoint, audience, mockRequests(new Response(null, { status }))),
      new RegExp(`^Error: Protected API returned HTTP ${status}$`),
    );
  }
});

test('reports the planned maintenance response as a failed read', async () => {
  await rejects(
    signedInRead(endpoint, audience, mockRequests(Response.json({ status: 'DRAINED' }, { status: 503 }))),
    /^Error: Protected API returned HTTP 503$/,
  );
});

test('the DC verification read fails in maintenance and passes once DC reopens', async () => {
  const dcEndpoint = 'https://verify.snowman.example.org/app/info';
  const dcRequests = (response) => mockRequests(response, undefined, dcEndpoint);

  await rejects(
    signedInRead(dcEndpoint, audience, dcRequests(Response.json({ status: 'DRAINED' }, { status: 503 }))),
    /^Error: Protected API returned HTTP 503$/,
  );
  await signedInRead(dcEndpoint, audience, dcRequests(Response.json({ id: 1, version: null })));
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

test('registers snowmanIapRead and returns synthetic results for accepted and rejected reads', async (t) => {
  const entryPoint = require.resolve('../synthetics/iap-read');
  const framework = createRequire(entryPoint).resolve('@google-cloud/functions-framework');
  const registrations = new Map();
  require.cache[framework] = {
    exports: { http: (name, handler) => registrations.set(name, handler) },
  };
  t.after(() => {
    delete require.cache[entryPoint];
    delete require.cache[framework];
  });

  require(entryPoint);
  deepEqual([...registrations.keys()], ['snowmanIapRead']);
  const handler = registrations.get('snowmanIapRead');
  equal(typeof handler, 'function');

  const originalEnv = { ...process.env };
  t.after(() => {
    for (const key of ['IAP_READ_URL', 'IAP_AUDIENCE']) {
      if (Object.hasOwn(originalEnv, key)) process.env[key] = originalEnv[key];
      else delete process.env[key];
    }
  });
  process.env.IAP_READ_URL = endpoint;
  process.env.IAP_AUDIENCE = audience;

  let apiResponse = Response.json({ id: 1, version: '1' });
  t.mock.method(globalThis, 'fetch', (...args) => mockRequests(apiResponse)(...args));
  async function invoke() {
    let result;
    await handler({ get: () => 'fixture-execution' }, { send: (body) => { result = body; } });
    return result.synthetic_generic_result_v1;
  }

  equal((await invoke()).ok, true);
  apiResponse = new Response(null, { status: 403 });
  const rejected = await invoke();
  equal(rejected.ok, false);
  equal(rejected.generic_error.error_message, 'Protected API returned HTTP 403');
});

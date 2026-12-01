const { deepEqual, equal, rejects } = require('node:assert/strict');
const dns = require('node:dns/promises');
const { EventEmitter } = require('node:events');
const https = require('node:https');
const { createRequire } = require('node:module');
const { Readable } = require('node:stream');
const { test } = require('node:test');
const { signedInRead: probeRead } = require('../synthetics/iap-read/read');

const endpoint = 'https://snowman.example.org/app/info';
const audience = '123456789012-fixture.apps.googleusercontent.com';
const lbIp = '192.0.2.10';

function mockRequests(apiResponse, metadataResponse = new Response('fixture-token'), apiEndpoint = endpoint) {
  return {
    lookup: async (hostname, options) => {
      equal(hostname, new URL(apiEndpoint).hostname);
      deepEqual(options, { all: true });
      return [{ address: lbIp, family: 4 }];
    },
    request: async (url, options) => {
      deepEqual(url.origin, 'http://metadata.google.internal');
      deepEqual(url.pathname, '/computeMetadata/v1/instance/service-accounts/default/identity');
      deepEqual(url.searchParams.get('audience'), audience);
      deepEqual(options.headers, { 'Metadata-Flavor': 'Google' });
      return metadataResponse;
    },
    get: (url, options, onResponse) => {
      equal(url.href, apiEndpoint);
      equal(options.agent, false);
      equal(options.family, 4);
      options.lookup(url.hostname, {}, (error, address, family) => {
        deepEqual([error, address, family], [null, lbIp, 4]);
      });
      equal(options.headers.Authorization, 'Bearer fixture-token');
      const response = Readable.from(apiResponse.body ?? []);
      response.statusCode = apiResponse.status;
      response.headers = Object.fromEntries(apiResponse.headers);
      onResponse(response);
      return new EventEmitter();
    },
  };
}

function signedInRead(url, audience, dependencies) {
  return probeRead(url, audience, lbIp, dependencies);
}

test('refuses to mint or send a token before the hostname resolves only to the load balancer', async (t) => {
  const request = t.mock.fn();
  const get = t.mock.fn();
  const lb = { address: lbIp, family: 4 };
  const dc = { address: '192.0.2.20', family: 4 };
  for (const addresses of [[], [dc], [lb, dc]]) {
    await rejects(
      signedInRead(endpoint, audience, { lookup: async () => addresses, request, get }),
      /^Error: Probe hostname does not resolve exclusively to the IAP load balancer$/,
    );
  }
  equal(request.mock.callCount(), 0);
  equal(get.mock.callCount(), 0);
});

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

test('logs only allowlisted evidence from a rejected API response', async (t) => {
  const warn = t.mock.method(console, 'warn', () => {});
  const response = Response.json({
    status: 'DRAINED', revision: 'snowman-00001-abc', ignored: 'fixture-private-data',
  }, {
    status: 503,
    headers: { 'Retry-After': '60', 'X-Snowman-Health-Origin': 'cloud-run', 'Set-Cookie': 'fixture-cookie' },
  });
  await rejects(
    signedInRead(endpoint, audience, mockRequests(response)),
    /^Error: Protected API returned HTTP 503$/,
  );
  await rejects(
    signedInRead(endpoint, audience, mockRequests(new Response('x'.repeat(4097), { status: 503 }))),
    /^Error: Protected API returned HTTP 503$/,
  );
  equal(warn.mock.callCount(), 1);
  deepEqual(JSON.parse(warn.mock.calls[0].arguments[0]), {
    message: 'Protected API rejected probe',
    httpStatus: 503,
    status: 'DRAINED',
    retryAfter: '60',
    healthOrigin: 'cloud-run',
    revision: 'snowman-00001-abc',
  });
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
    for (const key of ['IAP_READ_URL', 'IAP_AUDIENCE', 'IAP_LB_IP']) {
      if (Object.hasOwn(originalEnv, key)) process.env[key] = originalEnv[key];
      else delete process.env[key];
    }
  });
  process.env.IAP_READ_URL = endpoint;
  process.env.IAP_AUDIENCE = audience;
  process.env.IAP_LB_IP = lbIp;

  let apiResponse = Response.json({ id: 1, version: '1' });
  t.mock.method(dns, 'lookup', (...args) => mockRequests(apiResponse).lookup(...args));
  t.mock.method(globalThis, 'fetch', (...args) => mockRequests(apiResponse).request(...args));
  t.mock.method(https, 'get', (...args) => mockRequests(apiResponse).get(...args));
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

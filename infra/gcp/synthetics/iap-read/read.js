const dns = require('node:dns/promises');
const https = require('node:https');
const { isIP, isIPv4 } = require('node:net');

async function readRejectionBody(response) {
  try {
    const chunks = [];
    let length = 0;
    for await (const chunk of response) {
      length += chunk.length;
      if (length > 4096) return null;
      chunks.push(chunk);
    }
    return JSON.parse(Buffer.concat(chunks).toString('utf8'));
  } catch {
    return null;
  }
}

async function logRejection(response) {
  const body = await readRejectionBody(response);
  const fields = {};
  const retryAfter = response.headers['retry-after'];
  const healthOrigin = response.headers['x-snowman-health-origin'];
  if (typeof body?.status === 'string' && /^[A-Z][A-Z_]{0,31}$/.test(body.status)) {
    fields.status = body.status;
  }
  if (typeof retryAfter === 'string' && (/^[0-9]{1,10}$/.test(retryAfter) ||
      (retryAfter.length === 29 && new Date(retryAfter).toUTCString() === retryAfter))) {
    fields.retryAfter = retryAfter;
  }
  if (healthOrigin === 'cloud-run') fields.healthOrigin = healthOrigin;
  if (typeof body?.revision === 'string' && /^[a-z][a-z0-9-]{0,62}$/.test(body.revision)) {
    fields.revision = body.revision;
  }
  if (Object.keys(fields).length) {
    console.warn(JSON.stringify({ message: 'Protected API rejected probe', httpStatus: response.statusCode, ...fields }));
  }
}

function requestAppInfo(url, ip, token, get) {
  return new Promise((resolve, reject) => {
    const request = get(url, {
      agent: false,
      family: 4,
      lookup: (_hostname, _options, callback) => callback(null, ip, 4),
      headers: { Authorization: `Bearer ${token}`, Accept: 'application/json' },
      signal: AbortSignal.timeout(12000),
    }, async (response) => {
      if (response.statusCode !== 200) {
        await logRejection(response);
        reject(new Error(`Protected API returned HTTP ${response.statusCode}`));
        return;
      }
      try {
        const chunks = [];
        for await (const chunk of response) chunks.push(chunk);
        resolve(JSON.parse(Buffer.concat(chunks).toString('utf8')));
      } catch {
        reject(new Error('Protected API did not return application info'));
      }
    });
    request.on('error', () => reject(new Error('Protected API request failed')));
  });
}

async function signedInRead(readUrl, audience, lbIp, {
  request = fetch, lookup = dns.lookup, get = https.get,
} = {}) {
  const target = new URL(readUrl);
  if (target.protocol !== 'https:' || isIP(target.hostname) || !isIPv4(lbIp)) {
    throw new Error('Probe load balancer configuration is invalid');
  }
  const addresses = await lookup(target.hostname, { all: true }).catch(() => []);
  if (addresses.length === 0 || addresses.some(({ address }) => address !== lbIp)) {
    throw new Error('Probe hostname does not resolve exclusively to the IAP load balancer');
  }

  const identityUrl = new URL('http://metadata.google.internal/computeMetadata/v1/instance/service-accounts/default/identity');
  identityUrl.searchParams.set('audience', audience);
  identityUrl.searchParams.set('format', 'full');

  const identity = await request(identityUrl, {
    headers: { 'Metadata-Flavor': 'Google' },
    redirect: 'error',
    signal: AbortSignal.timeout(3000),
  }).catch(() => { throw new Error('Probe identity request failed'); });
  if (!identity.ok) {
    throw new Error(`Probe identity endpoint returned HTTP ${identity.status}`);
  }
  const result = await requestAppInfo(target, lbIp, await identity.text(), get);
  if (!Number.isInteger(result?.id) || (result.version !== null && typeof result.version !== 'string')) {
    throw new Error('Protected API did not return application info');
  }
}

module.exports = { signedInRead };

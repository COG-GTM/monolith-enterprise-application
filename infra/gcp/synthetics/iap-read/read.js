async function signedInRead(readUrl, audience, request = fetch) {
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
  const token = await identity.text();
  const response = await request(readUrl, {
    method: 'GET',
    headers: { Authorization: `Bearer ${token}`, Accept: 'application/json' },
    redirect: 'manual',
    signal: AbortSignal.timeout(12000),
  }).catch(() => { throw new Error('Protected API request failed'); });
  if (response.status !== 200) {
    throw new Error(`Protected API returned HTTP ${response.status}`);
  }
  const result = await response.json().catch(() => null);
  if (!Number.isInteger(result?.id) || (result.version !== null && typeof result.version !== 'string')) {
    throw new Error('Protected API did not return application info');
  }
}

module.exports = { signedInRead };

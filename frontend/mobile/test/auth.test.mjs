import assert from 'node:assert/strict';
import test from 'node:test';
import { createAuthApi, readAccountLink } from '../src/auth.ts';

const user = { id: 'auth-id', email: 'person@example.test' };
const callback = 'https://nexora.example.test/auth/confirm';

test('only accepts the expected fragment on a configured return route', () => {
  const tokenHash = 'fake_hash_123456789012345';
  const origin = new URL(callback).origin;
  assert.deepEqual(readAccountLink(callback + '#type=recovery&token_hash=' + tokenHash, origin), { type: 'recovery', tokenHash });
  assert.deepEqual(readAccountLink('nexora://auth/confirm#type=invite&token_hash=' + tokenHash), { type: 'invite', tokenHash });
  for (const fragment of ['?type=recovery&token_hash=' + tokenHash, '#access_token=secret&type=recovery',
    '#type=recovery&token_hash=' + tokenHash + '&token_hash=' + tokenHash, '#type=other&token_hash=' + tokenHash]) {
    assert.equal(readAccountLink(callback + fragment, origin), 'invalid');
  }
  assert.equal(readAccountLink('https://other.example.test/auth/confirm#type=recovery&token_hash=' + tokenHash, origin), undefined);
  assert.equal(readAccountLink(origin + '/admin#type=recovery&token_hash=' + tokenHash, origin), undefined);
});

test('expired or used recovery links produce the same message and are exchanged by POST', async () => {
  for (const error_code of ['otp_expired', 'bad_jwt', 'validation_failed']) {
    const link = { type: 'recovery', tokenHash: 'fake_token_hash_123456789' };
    const api = createAuthApi('https://auth.example.test', undefined, async (url, options) => {
      assert.equal(url.pathname, '/verify');
      assert.equal(url.search, '');
      assert.deepEqual(JSON.parse(options.body), { type: link.type, token_hash: link.tokenHash });
      return Response.json({ error_code }, { status: 403 });
    });
    await assert.rejects(() => api.verifyAccountLink(link), /ha caducado, ya se usó o no es válido/);
  }
});

test('password change uses a nonce when required and requests global logout after the update', async () => {
  const calls = [];
  const api = createAuthApi('https://auth.example.test', undefined, async (url, options) => {
    calls.push(url.pathname + url.search);
    assert.equal(options.headers.Authorization, 'Bearer access');
    if (url.pathname === '/reauthenticate') assert.equal(options.method, 'GET');
    if (url.pathname === '/user') {
      assert.equal(options.method, 'PUT');
      const body = JSON.parse(options.body);
      if (!body.nonce) return Response.json({ error_code: 'reauthentication_needed' }, { status: 422 });
      assert.deepEqual(body, { password: 'testing-password', nonce: '839123' });
    }
    return new Response(null, { status: 204 });
  });
  await assert.rejects(() => api.updatePassword('access', 'testing-password'), { code: 'reauthentication_needed' });
  await api.reauthenticate('access');
  assert.equal(await api.updatePassword('access', 'testing-password', '839123'), true);
  assert.deepEqual(calls, ['/user', '/reauthenticate', '/user', '/logout?scope=global']);
});

test('registers through the Auth server', async () => {
  const api = createAuthApi('https://example.supabase.co/auth/v1', 'sb_publishable_test', async (url, options) => {
    assert.equal(url.pathname, '/auth/v1/signup');
    assert.equal(options.headers.apikey, 'sb_publishable_test');
    assert.deepEqual(JSON.parse(options.body), { email: user.email, password: 'testing-password' });
    return Response.json({ user, access_token: 'access' });
  });
  assert.deepEqual(await api.signUp(user.email, 'testing-password'), { session: { user, accessToken: 'access' } });
});

test('registration can require confirmation before opening a session', async () => {
  const api = createAuthApi('http://127.0.0.1:55421', undefined, async () => Response.json(user));
  assert.deepEqual(await api.signUp(user.email, 'testing-password'), { session: null });
});

test('signs in and revokes the local Auth session when signing out', async () => {
  const api = createAuthApi('http://127.0.0.1:55421', undefined, async (url, options) => {
    if (url.pathname === '/token') {
      assert.equal(url.searchParams.get('grant_type'), 'password');
      return Response.json({ user, access_token: 'access' });
    }
    assert.equal(url.pathname, '/logout');
    assert.equal(options.headers.Authorization, 'Bearer access');
    return new Response(null, { status: 204 });
  });
  await api.signOut(await api.signIn(user.email, 'testing-password'));
});

test('rejects insecure remote endpoints and secret keys', async () => {
  const reject = async () => assert.fail('Unexpected request');
  await assert.rejects(() => createAuthApi('http://example.test', undefined, reject).signIn(user.email, 'test'), /HTTPS/);
  await assert.rejects(() => createAuthApi('https://example.test', 'sb_secret_test', reject).signIn(user.email, 'test'), /publicable/);
});

test('lists verified TOTP factors and completes a challenge with the account token', async () => {
  const calls = [];
  const api = createAuthApi('https://example.supabase.co/auth/v1', 'sb_publishable_test', async (url, options) => {
    assert.equal(options.headers.Authorization, 'Bearer account-token');
    calls.push([options.method, url.pathname, options.body && JSON.parse(options.body)]);
    if (url.pathname.endsWith('/user')) return Response.json({ factors: [
      { id: 't1', factor_type: 'totp', status: 'verified', friendly_name: 'Teléfono' },
      { id: 't2', factor_type: 'totp', status: 'unverified' },
      { id: 's1', factor_type: 'phone', status: 'verified' },
    ] });
    if (url.pathname.endsWith('/challenge')) return Response.json({ id: 'challenge-id' });
    return Response.json({ access_token: 'mfa-token' });
  });
  const signal = new AbortController().signal;
  assert.deepEqual(await api.totpFactors('account-token', signal), [{ id: 't1', label: 'Teléfono' }]);
  assert.equal(await api.verifyTotp('account-token', 't1', '123456', signal), 'mfa-token');
  assert.deepEqual(calls, [
    ['GET', '/auth/v1/user', undefined], ['POST', '/auth/v1/factors/t1/challenge', {}],
    ['POST', '/auth/v1/factors/t1/verify', { challenge_id: 'challenge-id', code: '123456' }],
  ]);
});

import assert from 'node:assert/strict';
import test from 'node:test';
import { createAuthApi } from '../src/auth.ts';

const user = { id: 'auth-id', email: 'person@example.test' };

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

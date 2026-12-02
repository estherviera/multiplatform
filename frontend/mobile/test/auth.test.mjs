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

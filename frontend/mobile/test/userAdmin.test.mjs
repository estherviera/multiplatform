import assert from 'node:assert/strict';
import test from 'node:test';
import { createUserAdminApi, UserAdminError } from '../src/userAdmin.ts';

const run = operation => operation('normal-token', new AbortController().signal);
const empty = { items: [], limit: 20, offset: 0, hasMore: false };

test('public recovery sends only the email to Ktor without a session', async () => {
  const api = createUserAdminApi('https://api.example.test', async (url, request) => {
    assert.equal(url.pathname, '/api/v1/auth/recovery');
    assert.equal(request.headers.Authorization, undefined);
    assert.deepEqual(JSON.parse(request.body), { email: 'person@example.test' });
    return Response.json({ accepted: true }, { status: 202 });
  });
  await api.requestRecovery('person@example.test');
});

test('uses the step-up token for global filters and retains company-scoped invitation routes', async () => {
  const api = createUserAdminApi('https://api.example.test', async (url, request) => {
    if (url.pathname === '/api/v1/platform/users') {
      assert.equal(request.headers.Authorization, 'Bearer mfa-token');
      assert.equal(url.searchParams.get('q'), 'Alicia');
      assert.equal(url.searchParams.get('companyId'), 'company');
      assert.equal(url.searchParams.get('role'), 'trainer');
      assert.equal(url.searchParams.get('status'), 'disabled');
      assert.equal(url.searchParams.get('offset'), '20');
      return Response.json(empty);
    }
    assert.equal(url.pathname, '/api/v1/companies/company/user-administration/invitations');
    assert.equal(request.headers.Authorization, 'Bearer normal-token');
    assert.deepEqual(JSON.parse(request.body), { email: 'new@example.test', role: 'member' });
    return Response.json({ id: 'invite', status: 'pending', delivery: 'failed' });
  });
  assert.deepEqual(await api.users(run, { search: 'Alicia', companyId: 'company', role: 'trainer', status: 'disabled' }, 20, 'mfa-token'), empty);
  assert.equal((await api.invite(run, 'company', false, 'new@example.test', 'member')).delivery, 'failed');
});

test('prompts for recent MFA and clears a rejected regular session through RunVerified', async () => {
  const api = createUserAdminApi('https://api.example.test', async url => url.pathname.includes('/platform/')
    ? Response.json({ error: { code: 'mfa_reauthentication_required' } }, { status: 403 })
    : new Response(null, { status: 401 }));
  await assert.rejects(() => api.users(run, { search: '' }, 0), error => error instanceof UserAdminError && error.requiresMfa);
  assert.equal(await api.access(run), null);
});

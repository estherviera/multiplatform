import assert from 'node:assert/strict';
import { createHmac, randomBytes } from 'node:crypto';
import { setTimeout as delay } from 'node:timers/promises';
import { createAuthApi, readAccountLink } from '../../frontend/mobile/src/auth.ts';

export async function verifyAccountEmail({ issuer, api, inbox, callback, serviceKey, query, waitFor, globalEmail, globalPass }) {
  const password = () => 'Nexora!' + randomBytes(16).toString('hex');
  const auth = createAuthApi(issuer, undefined, fetch, callback);
  const origin = new URL(callback).origin;
  const attempted = status => { assert.ok(status, 'Expected authentication or account operation to succeed'); };
  const request = async (base, path, method = 'GET', token, data) => {
    const response = await fetch(base + path, {
      method, signal: AbortSignal.timeout(20_000),
      headers: { ...(token ? { Authorization: 'Bearer ' + token } : {}), ...(data ? { 'Content-Type': 'application/json' } : {}) },
      body: data && JSON.stringify(data),
    });
    const result = await response.json().catch(() => undefined);
    return { status: response.status, result };
  };
  const authRequest = (path, method, token, data) => request(issuer, path, method, token, data);
  const ktor = (path, token, method, data) => request(api, '/api/v1' + path, method, token, data);
  const codeOf = response => response.result?.error?.code ?? response.result?.error_code ?? 'unknown';
  const expect = (response, status, operation) => assert.equal(response.status, status, operation + ' (' + codeOf(response) + ')');
  const emailLink = async (email, type, seen = new Set()) => {
    let url;
    await waitFor('Mailpit ' + type, async () => {
      try {
        const { messages } = await fetch(inbox + '/api/v1/messages').then(response => response.json());
        for (const candidate of messages ?? []) {
          if (seen.has(candidate.ID) || !candidate.To?.some(address => address.Address === email)) continue;
          const message = await fetch(inbox + '/api/v1/message/' + candidate.ID).then(response => response.json());
          const href = /href="([^"]+)"/i.exec(message.HTML ?? '')?.[1]?.replaceAll('&amp;', '&');
          if (!href || !(href.startsWith(callback + '#'))) continue;
          if (readAccountLink(href, origin)?.type !== type) continue;
          seen.add(candidate.ID);
          url = href;
          return true;
        }
      } catch (error) {
        if (!(error instanceof TypeError)) throw error;
      }
      return false;
    }, 20);
    return url;
  };
  const login = async (email, pass) => {
    const session = await auth.signIn(email, pass);
    expect(await ktor('/me/profile/initialize', session.accessToken, 'POST'), 204, 'Initialize profile');
    return session;
  };

  const organizerPass = password(), clientPass = password(), invitePass = password();
  const organizerEmail = 'organizer@qa.example';
  expect(await authRequest('/admin/users', 'POST', serviceKey, { email: organizerEmail, password: organizerPass, email_confirm: true }),
    200, 'Create isolated test actor');
  const organizer = await login(organizerEmail, organizerPass);
  const global = await login(globalEmail, globalPass);
  const company = 'ba362290-fda6-489c-bd82-d527bb1f3880';
  query(`BEGIN;
    INSERT INTO nexora.companies (id, slug, name) VALUES ('${company}', 'account-mail-demo', 'Academia de pruebas');
    INSERT INTO nexora.company_memberships(company_id, user_id, role, status)
    VALUES ('${company}', '${organizer.user.id}', 'company_admin', 'active'); COMMIT;`);

  const clientEmail = 'student@qa.example';
  assert.equal((await auth.signUp(clientEmail, clientPass)).session, null);
  await assert.rejects(() => auth.signIn(clientEmail, clientPass), { code: 'email_not_confirmed' });
  const confirmation = readAccountLink(await emailLink(clientEmail, 'email'), origin);
  attempted(await auth.verifyAccountLink(confirmation));
  const client = await login(clientEmail, clientPass);
  assert.equal((await ktor('/me/user-administration', client.accessToken)).result?.companyAvailable, false);

  const companyAdmin = '/companies/' + company + '/user-administration';
  expect(await ktor(companyAdmin + '/members', client.accessToken), 404, 'Client may not read company users');
  expect(await ktor('/companies/' + company + '/memberships/' + organizer.user.id + '/suspend',
    organizer.accessToken, 'POST'), 409, 'Last administrator protected');
  const invitedEmail = 'invited@qa.example';
  const invitePath = companyAdmin + '/invitations';
  const existing = await ktor(invitePath, organizer.accessToken, 'POST', { email: clientEmail, role: 'member' });
  expect(existing, 200, 'Invite existing account');
  assert.equal(existing.result?.delivery, 'sent');
  const existingLink = readAccountLink(await emailLink(clientEmail, 'magiclink'), origin);
  assert.equal((await auth.verifyAccountLink(existingLink)).user.id, client.user.id);
  const existingInvitation = await ktor('/me/invitations/' + existing.result.id, client.accessToken);
  assert.equal(existingInvitation.result?.companyName, 'Academia de pruebas');
  expect(await ktor(invitePath + '/' + existing.result.id + '/revoke', organizer.accessToken, 'POST'), 200, 'Revoke an invitation');
  expect(await ktor('/me/invitations/' + existing.result.id + '/accept', client.accessToken, 'POST'), 409, 'Revoked invitations cannot be accepted');
  const created = await ktor(invitePath, organizer.accessToken, 'POST', { email: invitedEmail, role: 'member' });
  expect(created, 200, 'Invite new email');
  assert.equal(created.result?.delivery, 'sent');
  const duplicate = await ktor(invitePath, organizer.accessToken, 'POST', { email: invitedEmail, role: 'member' });
  assert.equal(duplicate.result?.id, created.result.id);
  assert.equal(duplicate.result?.delivery, 'unchanged');
  const seenInvites = new Set();
  await emailLink(invitedEmail, 'invite', seenInvites);
  await delay(1_100);
  const resent = await ktor(invitePath + '/' + created.result.id + '/resend', organizer.accessToken, 'POST');
  expect(resent, 200, 'Resend a new identity invitation');
  assert.equal(resent.result?.delivery, 'sent');
  const inviteUrl = await emailLink(invitedEmail, 'invite', seenInvites);
  const invited = await auth.verifyAccountLink(readAccountLink(inviteUrl, origin));
  attempted(await auth.updatePassword(invited.accessToken, invitePass));
  const invitedLogin = await login(invitedEmail, invitePass);
  expect(await ktor('/me/invitations/' + created.result.id + '/accept', invitedLogin.accessToken, 'POST'), 200, 'Accept membership');
  expect(await ktor('/companies/' + company + '/memberships/' + invitedLogin.user.id + '/suspend',
    organizer.accessToken, 'POST'), 200, 'Suspend membership');
  expect(await ktor('/auth/me', invitedLogin.accessToken), 200, 'Enterprise suspension preserves account session');
  expect(await ktor('/companies/' + company + '/memberships/' + invitedLogin.user.id + '/reactivate',
    organizer.accessToken, 'POST'), 200, 'Reactivate membership');

  const otherSession = await login(clientEmail, clientPass);
  const changed = password();
  attempted(await auth.updatePassword(client.accessToken, changed));
  expect(await ktor('/auth/me', otherSession.accessToken), 401, 'Password change revokes a different open session');
  await assert.rejects(() => auth.signIn(clientEmail, clientPass), { code: 'invalid_credentials' });
  const clientAgain = await login(clientEmail, changed);
  const publicRecovery = await ktor('/auth/recovery', undefined, 'POST', { email: clientEmail });
  expect(publicRecovery, 202, 'Public recovery');
  assert.deepEqual(await ktor('/auth/recovery', undefined, 'POST', { email: 'missing@qa.example' }), publicRecovery);
  const seenRecovery = new Set();
  const recovery = readAccountLink(await emailLink(clientEmail, 'recovery', seenRecovery), origin);
  const recoverySession = await auth.verifyAccountLink(recovery);
  await assert.rejects(() => auth.verifyAccountLink(recovery), /ha caducado, ya se usó o no es válido/);
  attempted(await auth.updatePassword(recoverySession.accessToken, password()));
  expect(await ktor('/auth/me', clientAgain.accessToken), 401, 'Password recovery revokes a previously open session');
  await delay(1_100);
  expect(await ktor('/auth/recovery', undefined, 'POST', { email: clientEmail }), 202, 'Request a replacement recovery link');
  const expired = readAccountLink(await emailLink(clientEmail, 'recovery', seenRecovery), origin);
  query(`UPDATE auth.users SET recovery_sent_at = now() - interval '1 day' WHERE id = '${client.user.id}';`);
  await assert.rejects(() => auth.verifyAccountLink(expired), /ha caducado, ya se usó o no es válido/);

  return { global, organizer, invitedLogin, login, globalPass, organizerPass, invitePass, company, authRequest, ktor, expect, emailLink, origin };
}

export async function verifyGlobalAccountActions(flow) {
  const { global, organizer, invitedLogin, authRequest, ktor, expect, emailLink } = flow;
  expect(await ktor('/platform/users', global.accessToken), 403, 'Global directory rejects missing MFA');
  expect(await ktor('/platform/users', organizer.accessToken), 403, 'Organizer cannot reach global directory');
  const factor = await authRequest('/factors', 'POST', global.accessToken, { factor_type: 'totp', friendly_name: 'QA' });
  expect(factor, 200, 'Enroll TOTP');
  const challenge = await authRequest('/factors/' + factor.result.id + '/challenge', 'POST', global.accessToken, {});
  expect(challenge, 200, 'Start TOTP challenge');
  const verified = await authRequest('/factors/' + factor.result.id + '/verify', 'POST', global.accessToken,
    { challenge_id: challenge.result.id, code: totp(factor.result.totp.secret) });
  expect(verified, 200, 'Verify TOTP');
  const token = verified.result.access_token;
  const userPath = '/platform/users/' + invitedLogin.user.id;
  expect(await ktor('/platform/users?q=invited%40qa.example&role=member', token), 200, 'MFA directory and filters');
  expect(await ktor(userPath + '/recovery', token, 'POST'), 204, 'Admin recovery email');
  await emailLink('invited@qa.example', 'recovery');
  expect(await ktor(userPath + '/suspend', token, 'POST'), 204, 'Suspend global account');
  expect(await ktor('/auth/me', invitedLogin.accessToken), 401, 'Globally suspended account loses open session access');
  expect(await ktor(userPath + '/reactivate', token, 'POST'), 204, 'Reactivate global account');
  expect(await ktor('/auth/me', invitedLogin.accessToken), 200, 'Reactivated account regains session access');
  expect(await ktor('/platform/courses', token), 200, 'Course administration remains usable');
  return factor.result.totp.secret;
}

export function totp(secret) {
  let value = 0, bits = 0;
  const key = [];
  for (const character of secret.replace(/=+$/, '').toUpperCase()) {
    value = (value << 5) | 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'.indexOf(character);
    bits += 5;
    if (bits >= 8) { bits -= 8; key.push((value >>> bits) & 255); }
  }
  const counter = Buffer.alloc(8);
  counter.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 30_000)));
  const hash = createHmac('sha1', Buffer.from(key)).update(counter).digest();
  return String((hash.readUInt32BE(hash.at(-1) & 15) & 0x7fffffff) % 1_000_000).padStart(6, '0');
}

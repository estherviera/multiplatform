// Recorrido de cuentas sin correo contra GoTrue (autoconfirmación) y Ktor reales.
// Cubre lo que usa la app Android: registro como cliente sin empresa, invitación dentro de la app
// por UUID (idempotente y solo aceptable por su destinatario), membresías, cambio de contraseña,
// MFA del administrador global y acciones de cuenta. No hay correos ni enlaces de retorno.
import assert from 'node:assert/strict';
import { createHmac, randomBytes } from 'node:crypto';

export async function verifyAccounts({ issuer, api, serviceKey, query, globalEmail, globalPass }) {
  const password = () => 'Nexora!' + randomBytes(16).toString('hex');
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
  const login = async (email, pass) => {
    const session = await authRequest('/token?grant_type=password', 'POST', undefined, { email, password: pass });
    expect(session, 200, 'Sign in ' + email);
    expect(await ktor('/me/profile/initialize', session.result.access_token, 'POST'), 204, 'Initialize profile');
    return { token: session.result.access_token, id: session.result.user.id };
  };

  // Organizador creado por la administración (como Initialize-DemoAccounts.ps1), ya confirmado.
  const organizerEmail = 'organizer@qa.example', organizerPass = password();
  expect(await authRequest('/admin/users', 'POST', serviceKey, { email: organizerEmail, password: organizerPass, email_confirm: true }),
    200, 'Create organizer');
  const organizer = await login(organizerEmail, organizerPass);
  const global = await login(globalEmail, globalPass);
  const company = 'ba362290-fda6-489c-bd82-d527bb1f3880';
  query(`BEGIN;
    INSERT INTO nexora.companies (id, slug, name) VALUES ('${company}', 'account-demo', 'Academia de pruebas');
    INSERT INTO nexora.company_memberships(company_id, user_id, role, status)
    VALUES ('${company}', '${organizer.id}', 'company_admin', 'active'); COMMIT;`);

  // Registro desde la app: entra directamente como cliente, sin acceso a empresas.
  const clientEmail = 'student@qa.example', clientPass = password();
  const signup = await authRequest('/signup', 'POST', undefined, { email: clientEmail, password: clientPass });
  expect(signup, 200, 'Sign up');
  assert.ok(signup.result?.access_token, 'Sign up must return a session: the project may not require email confirmation');
  const client = await login(clientEmail, clientPass);
  assert.equal((await ktor('/me/user-administration', client.token)).result?.companyAvailable, false);
  assert.deepEqual((await ktor('/me/companies', client.token)).result?.items, []);
  expect(await ktor('/companies/' + company + '/user-administration/members', client.token), 404, 'Client may not read company users');

  // El organizador busca la cuenta por su correo exacto y la invita por UUID.
  const candidates = '/companies/' + company + '/user-administration/candidates?email=';
  const found = await ktor(candidates + encodeURIComponent(clientEmail), organizer.token);
  expect(found, 200, 'Candidate lookup');
  assert.deepEqual(found.result.items.map(item => [item.id, item.member]), [[client.id, false]]);
  assert.deepEqual((await ktor(candidates + encodeURIComponent('missing@qa.example'), organizer.token)).result?.items, []);
  expect(await ktor(candidates + encodeURIComponent(clientEmail), client.token), 404, 'Clients cannot look up accounts');

  const invite = data => ktor('/companies/' + company + '/invitations', organizer.token, 'POST', data);
  const created = await invite({ inviteeUserId: client.id, role: 'member' });
  expect(created, 201, 'Invite by UUID');
  const replay = await invite({ inviteeUserId: client.id, role: 'member' });
  expect(replay, 200, 'Repeated invitation is idempotent');
  assert.equal(replay.result.id, created.result.id);

  const otherEmail = 'other@qa.example', otherPass = password();
  expect(await authRequest('/signup', 'POST', undefined, { email: otherEmail, password: otherPass }), 200, 'Second sign up');
  const other = await login(otherEmail, otherPass);
  const stolen = await ktor('/me/invitations/' + created.result.id + '/accept', other.token, 'POST');
  assert.ok([403, 404].includes(stolen.status), 'Another account cannot accept (' + stolen.status + ')');
  expect(await ktor('/me/invitations/' + created.result.id + '/accept', client.token, 'POST'), 200, 'Invitee accepts');
  expect(await ktor('/me/invitations/' + created.result.id + '/accept', client.token, 'POST'), 200, 'Accepting again is an idempotent replay');
  const memberships = (await ktor('/me/companies', client.token)).result?.items ?? [];
  assert.equal(memberships.filter(item => item.id === company).length, 1, 'Exactly one membership');
  assert.equal((await ktor(candidates + encodeURIComponent(clientEmail), organizer.token)).result.items[0].member, true);

  // Revocar una invitación pendiente; ya no se puede aceptar. No existen reenvíos ni correos.
  const pending = await invite({ inviteeUserId: other.id, role: 'trainer' });
  expect(pending, 201, 'Invite second account');
  const adminPath = '/companies/' + company + '/user-administration/invitations/' + pending.result.id;
  expect(await ktor(adminPath + '/resend', organizer.token, 'POST'), 404, 'Resending by email no longer exists');
  expect(await ktor(adminPath + '/revoke', organizer.token, 'POST'), 200, 'Revoke an invitation');
  expect(await ktor('/me/invitations/' + pending.result.id + '/accept', other.token, 'POST'), 409, 'Revoked invitations cannot be accepted');
  expect(await ktor('/companies/' + company + '/user-administration/invitations', organizer.token, 'POST',
    { email: otherEmail, role: 'member' }), 404, 'Email invitations no longer exist');
  expect(await ktor('/auth/recovery', undefined, 'POST', { email: clientEmail }), 404, 'Email recovery no longer exists');

  expect(await ktor('/companies/' + company + '/memberships/' + organizer.id + '/suspend', organizer.token, 'POST'),
    409, 'Last administrator protected');
  expect(await ktor('/companies/' + company + '/memberships/' + client.id + '/suspend', organizer.token, 'POST'), 200, 'Suspend membership');
  expect(await ktor('/auth/me', client.token), 200, 'Company suspension preserves the account session');
  expect(await ktor('/companies/' + company + '/memberships/' + client.id + '/reactivate', organizer.token, 'POST'), 200, 'Reactivate membership');

  // Cambio de contraseña con la sesión abierta: revoca las demás sesiones.
  const second = await login(clientEmail, clientPass);
  const changed = password();
  expect(await authRequest('/user', 'PUT', client.token, { password: changed }), 200, 'Change password');
  expect(await authRequest('/logout?scope=global', 'POST', client.token), 204, 'Revoke sessions');
  expect(await ktor('/auth/me', second.token), 401, 'Password change revokes a different open session');
  expect(await authRequest('/token?grant_type=password', 'POST', undefined, { email: clientEmail, password: clientPass }),
    400, 'Old password is rejected');
  const clientAgain = await login(clientEmail, changed);

  // Administración global: exige TOTP; suspender y reactivar cuentas (sin recuperación por correo).
  expect(await ktor('/platform/users', global.token), 403, 'Global directory rejects missing MFA');
  expect(await ktor('/platform/users', organizer.token), 403, 'Organizer cannot reach global directory');
  const factor = await authRequest('/factors', 'POST', global.token, { factor_type: 'totp', friendly_name: 'QA' });
  expect(factor, 200, 'Enroll TOTP');
  const challenge = await authRequest('/factors/' + factor.result.id + '/challenge', 'POST', global.token, {});
  expect(challenge, 200, 'Start TOTP challenge');
  const verified = await authRequest('/factors/' + factor.result.id + '/verify', 'POST', global.token,
    { challenge_id: challenge.result.id, code: totp(factor.result.totp.secret) });
  expect(verified, 200, 'Verify TOTP');
  const token = verified.result.access_token;
  const userPath = '/platform/users/' + client.id;
  expect(await ktor('/platform/users?q=student%40qa.example', token), 200, 'MFA directory');
  expect(await ktor(userPath + '/recovery', token, 'POST'), 404, 'Admin recovery email no longer exists');
  expect(await ktor(userPath + '/suspend', token, 'POST'), 204, 'Suspend global account');
  expect(await ktor('/auth/me', clientAgain.token), 401, 'Globally suspended account loses session access');
  expect(await ktor(userPath + '/reactivate', token, 'POST'), 204, 'Reactivate global account');
  expect(await ktor('/auth/me', clientAgain.token), 200, 'Reactivated account regains session access');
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

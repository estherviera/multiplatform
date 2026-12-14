import { createHmac, generateKeyPairSync, randomBytes, randomUUID } from 'node:crypto';
import { spawn, spawnSync } from 'node:child_process';
import { readdirSync, readFileSync, unlinkSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { setTimeout as delay } from 'node:timers/promises';
import { verifyAccountEmail, verifyGlobalAccountActions } from './account-email-smoke.mjs';

const root = fileURLToPath(new URL('../..', import.meta.url));
const namespace = 'nexora-ci-' + randomUUID();
const database = namespace + '-db';
const auth = namespace + '-auth';
const emailSmoke = process.argv.includes('--account-email');
const callback = 'http://127.0.0.1:8083/auth/confirm';
const owned = [];
const cleanEnv = Object.fromEntries(Object.entries(process.env)
  .filter(([name]) => !/^(?:GOTRUE_|NEXORA_|SUPABASE_|FLYWAY_|PG[A-Z_])/.test(name)));
const secret = () => randomBytes(30).toString('hex');

function invoke(command, args, { env = cleanEnv, input, visible = false, expectFailure = false } = {}) {
  const result = spawnSync(command, args, {
    cwd: root, env, input, encoding: 'utf8', timeout: visible ? 480_000 : 60_000,
    stdio: [input ? 'pipe' : 'ignore', visible ? 'inherit' : 'pipe', visible ? 'inherit' : 'pipe'],
  });
  if (result.status !== 0 && !expectFailure) {
    throw new Error(command + ' ' + args[0] + ' failed (' + (result.error?.code || result.status) + ')');
  }
  return result;
}

const docker = (args, options) => invoke('docker', args, options);
const query = (sql, expectFailure = false) => docker(
  ['exec', '-i', database, 'psql', '-XAt', '-U', 'supabase_admin', '-d', 'postgres', '-v', 'ON_ERROR_STOP=1'],
  { input: sql, expectFailure },
);

async function waitFor(name, probe, attempts = 90) {
  for (let attempt = 0; attempt < attempts; attempt++) {
    if (await probe()) return;
    await delay(1_000);
  }
  throw new Error(name + ' did not become ready');
}

function start(name, port, image, settings, alias, args = []) {
  const bindings = Object.keys(settings).flatMap(key => ['--env', key]);
  docker(['run', '-d', '--name', name, '--label', 'nexora.ci=' + namespace, '--network', namespace,
    '--network-alias', alias, ...(port ? ['-p', port] : []), ...bindings, image, ...args], { env: { ...cleanEnv, ...settings } });
  owned.push(name);
}

function startMail() {
  const name = namespace + '-mail';
  start(name, '127.0.0.1::8025', 'axllent/mailpit:v1.27.10', {}, 'mail');
  const server = `const http = require('node:http');
    const kinds = { '/confirmation':'email', '/invite':'invite', '/recovery':'recovery', '/magic':'magiclink' };
    http.createServer((request, response) => {
      const kind = kinds[request.url]; if (!kind) { response.writeHead(404).end(); return; }
      response.setHeader('content-type','text/html');
      response.end('<a href="${callback}#token_hash={{ .TokenHash }}&amp;type=' + kind + '">Open Nexora</a>');
    }).listen(8080, '0.0.0.0');`;
  start(namespace + '-templates', null, 'node:24-alpine', {}, 'templates', ['node', '-e', server]);
  return 'http://' + docker(['port', name, '8025/tcp']).stdout.trim();
}

async function runAccountEmailSmoke(env, issuer, inbox, authSecret) {
  const jwt = Buffer.from(JSON.stringify({ alg: 'HS256', typ: 'JWT' })).toString('base64url') + '.' +
    Buffer.from(JSON.stringify({ role: 'service_role', iss: issuer, exp: Math.floor(Date.now() / 1000) + 3600 })).toString('base64url');
  const serviceKey = jwt + '.' + createHmac('sha256', authSecret).update(jwt).digest('base64url');
  const globalEmail = 'global@qa.example';
  const globalPass = 'Nexora!' + secret();
  const user = await fetch(issuer + '/admin/users', {
    method: 'POST', headers: { Authorization: 'Bearer ' + serviceKey, 'Content-Type': 'application/json' },
    body: JSON.stringify({ email: globalEmail, password: globalPass, email_confirm: true }),
    signal: AbortSignal.timeout(10_000),
  });
  if (!user.ok) throw new Error('GoTrue: test actor creation failed (' + user.status + ')');
  const globalId = (await user.json()).id;
  const api = 'http://127.0.0.1:18080';
  const ktorEnv = { ...env, NEXORA_ENV: 'local', NEXORA_HOST: '127.0.0.1', NEXORA_PORT: '18080', NEXORA_DB_ENABLED: 'true',
    NEXORA_RUNTIME_SSL_MODE: 'disable', NEXORA_PLATFORM_JDBC_URL: env.NEXORA_RUNTIME_JDBC_URL,
    NEXORA_PLATFORM_USER: 'app_platform', NEXORA_PLATFORM_SSL_MODE: 'disable', NEXORA_AUTH_ISSUER: issuer,
    NEXORA_AUTH_JWKS_URL: issuer + '/.well-known/jwks.json', NEXORA_AUTH_ALLOWED_ALGS: 'ES256',
    NEXORA_GLOBAL_ADMIN_SUB: globalId, NEXORA_AUTH_ADMIN_KEY: serviceKey, NEXORA_ACCOUNT_CALLBACK_URL: callback,
    NEXORA_CORS_ALLOWED_ORIGINS: 'http://localhost:8083,http://127.0.0.1:8083',
  };
  gradle(['installDist'], ktorEnv);
  const ktor = spawn(process.env.JAVA_HOME ? process.env.JAVA_HOME + '/bin/java' : 'java', [
    '-cp', 'backend/build/install/nexora-backend/lib/*', 'com.nexora.backend.bootstrap.SaasMainKt',
  ], { cwd: root, env: ktorEnv, stdio: ['ignore', 'inherit', 'inherit'] });
  try {
    await waitFor('Ktor account fixture', async () => {
      try { return (await fetch(api + '/health/ready', { signal: AbortSignal.timeout(1000) })).ok; }
      catch { return false; }
    }, 25);
    const flow = await verifyAccountEmail({ issuer, api, inbox, callback, serviceKey, query, waitFor, globalEmail, globalPass });
    const factor = await verifyGlobalAccountActions(flow);
    console.log('Account email, verified identity, MFA and session smoke checks passed.');
    const directoryOnly = process.argv.includes('--expo-android-directory');
    if (process.argv.includes('--expo-android') || directoryOnly) {
      const { verifyExpoAccounts } = await import('./account-expo-smoke.mjs');
      await verifyExpoAccounts(flow, factor, directoryOnly);
    }
  } finally {
    ktor.kill();
  }
}

function gradle(args, env) {
  const command = process.platform === 'win32' ? 'cmd.exe' : 'bash';
  const baseArgs = process.platform === 'win32' ? ['/d', '/c', 'gradlew.bat'] : ['./gradlew'];
  invoke(command, [...baseArgs, '-p', 'backend', '--no-daemon', ...args], { env, visible: true });
}

function assertExecutedTests() {
  const dir = new URL('../../backend/build/test-results/test/', import.meta.url);
  const files = readdirSync(dir).filter(name => /^TEST-.+\.xml$/.test(name));
  if (!files.length) throw new Error('Gradle did not produce test results');
  const skipped = files.reduce((total, file) => {
    const xml = readFileSync(new URL(file, dir), 'utf8');
    return total + Number(/<testsuite\b[^>]*\bskipped="(\d+)"/.exec(xml)?.[1] ?? 0);
  }, 0);
  if (skipped) throw new Error('Integration-enabled run skipped ' + skipped + ' tests');
}

function verifyAccountAdministration() {
  const [global, organizer, other, member, invitee, company, otherCompany, session] = Array.from({ length: 8 }, randomUUID);
  const verification = query(`
    BEGIN;
    INSERT INTO auth.users (id, email, email_confirmed_at) VALUES
      ('${global}', 'global@example.test', now()), ('${organizer}', 'organizer@example.test', now()),
      ('${other}', 'other@example.test', now()), ('${member}', 'member@example.test', now()),
      ('${invitee}', 'invitee@example.test', NULL);
    INSERT INTO auth.sessions (id, user_id, created_at, updated_at) VALUES ('${session}', '${member}', now(), now());
    INSERT INTO nexora.profiles (id, display_name) VALUES
      ('${global}', 'Global'), ('${organizer}', 'Organizador'), ('${other}', 'Otro'), ('${member}', 'Alicia');
    INSERT INTO nexora.companies (id, slug, name) VALUES ('${company}', 'account-alpha', 'Alpha'),
      ('${otherCompany}', 'account-beta', 'Beta');
    INSERT INTO nexora.company_memberships (company_id, user_id, role, status) VALUES
      ('${company}', '${organizer}', 'company_admin', 'active'), ('${otherCompany}', '${other}', 'company_admin', 'active'),
      ('${company}', '${member}', 'member', 'active');
    SET LOCAL ROLE app_runtime;
    SET LOCAL app.user_id = '${organizer}';
    DO $check$
    DECLARE first_invitation uuid;
    BEGIN
      IF NOT nexora.can_administer_users()
        OR NOT nexora.account_access_allowed('${member}', '${session}')
        OR nexora.account_access_allowed('${other}', '${session}')
        OR has_table_privilege('app_runtime', 'nexora.auth_account_directory', 'SELECT')
        OR EXISTS (SELECT FROM nexora.company_invitee('${otherCompany}', 'invitee@example.test'))
        OR EXISTS (SELECT FROM nexora.company_user_admin_rows('${otherCompany}', false, 21, 0))
        OR NOT EXISTS (SELECT FROM nexora.company_invitee('${company}', 'invitee@example.test'))
      THEN RAISE EXCEPTION 'Invalid account access isolation'; END IF;
      SELECT id INTO STRICT first_invitation FROM nexora.company_manage_email_invitation(
        '${company}', '${invitee}', 'member', NULL, 'create', NULL);
      IF first_invitation IS NULL OR first_invitation IS DISTINCT FROM (
        SELECT id FROM nexora.company_manage_email_invitation('${company}', '${invitee}', 'member', NULL, 'create', NULL) WHERE NOT notify)
      THEN RAISE EXCEPTION 'Invitation creation was not idempotent'; END IF;
      IF EXISTS (SELECT FROM nexora.company_manage_email_invitation('${otherCompany}', NULL, NULL, first_invitation, 'revoke', NULL))
      THEN RAISE EXCEPTION 'Cross-company invitation was visible'; END IF;
      IF (SELECT status FROM nexora.company_manage_email_invitation('${company}', NULL, NULL, first_invitation, 'revoke', NULL)) <> 'revoked'
      THEN RAISE EXCEPTION 'Invitation did not revoke'; END IF;
    END $check$;
    SET LOCAL app.user_id = '${member}';
    DO $check$ BEGIN
      IF nexora.can_administer_users() OR EXISTS (SELECT FROM nexora.company_user_admin_rows('${company}', false, 21, 0))
      THEN RAISE EXCEPTION 'Customer received administrative access'; END IF;
    END $check$;
    RESET ROLE;
    SET LOCAL ROLE app_platform;
    DO $check$ BEGIN
      IF NOT EXISTS (SELECT FROM nexora_platform.account_rows(NULL, 'Alicia', '${company}', 'member', 'active', 2, 0))
        OR EXISTS (SELECT FROM nexora_platform.account_rows(NULL, 'Alicia', '${otherCompany}', 'member', 'active', 2, 0))
        OR nexora_platform.set_account_disabled('${global}', '${organizer}', true, NULL) <> 'transfer_company_admin_first'
        OR nexora_platform.set_account_disabled('${global}', '${member}', true, NULL) <> 'ok'
      THEN RAISE EXCEPTION 'Invalid global directory or suspension'; END IF;
    END $check$;
    RESET ROLE;
    SET LOCAL ROLE app_runtime;
    DO $check$ BEGIN
      IF nexora.account_access_allowed('${member}', '${session}')
      THEN RAISE EXCEPTION 'Suspended account retained an open session'; END IF;
    END $check$;
    RESET ROLE;
    SET LOCAL ROLE app_platform;
    SELECT nexora_platform.set_account_disabled('${global}', '${member}', false, NULL);
    RESET ROLE;
    SET LOCAL ROLE app_runtime;
    DO $check$ BEGIN
      IF NOT nexora.account_access_allowed('${member}', '${session}')
      THEN RAISE EXCEPTION 'Reactivated account could not use valid session'; END IF;
    END $check$;
    RESET ROLE;
    DELETE FROM auth.sessions WHERE id = '${session}';
    SET LOCAL ROLE app_runtime;
    DO $check$ BEGIN
      IF nexora.account_access_allowed('${member}', '${session}')
      THEN RAISE EXCEPTION 'Revoked session remained usable'; END IF;
    END $check$;
    ROLLBACK;`, true);
  if (verification.status !== 0) throw new Error('Account administration SQL checks failed\n' + verification.stderr);
}

function verifyAndroidCatalog(env) {
  const companies = Object.fromEntries(['pixel', 'code', 'growth'].map(key => [
    key, { companyId: randomUUID(), adminId: randomUUID(), trainerId: randomUUID() },
  ]));
  const setup = Object.entries(companies).map(([key, { companyId, adminId, trainerId }]) => `
    INSERT INTO auth.users (id) VALUES ('${adminId}'), ('${trainerId}');
    INSERT INTO nexora.profiles (id, display_name) VALUES ('${adminId}', 'Admin'), ('${trainerId}', 'Trainer');
    INSERT INTO nexora.companies (id, slug, name) VALUES ('${companyId}', 'import-${key}', 'Import ${key}');
    INSERT INTO nexora.company_memberships (company_id, user_id, role, status) VALUES
      ('${companyId}', '${adminId}', 'company_admin', 'active'),
      ('${companyId}', '${trainerId}', 'trainer', 'active');
  `).join('\n');
  query('BEGIN;\n' + setup + '\nCOMMIT;');
  const file = 'backend/build/' + namespace + '-import.json';
  const fileUrl = new URL('../../' + file, import.meta.url);
  writeFileSync(fileUrl, JSON.stringify({ projectRef: null, companies }));
  try {
    const run = mode => gradle(['--offline', 'importAndroidCatalog', '--args=' + mode + ' ../' + file], env);
    const count = () => query("SELECT count(*) FROM nexora.courses c JOIN nexora.companies co ON co.id = c.company_id WHERE co.slug IN ('import-pixel','import-code','import-growth');").stdout.trim();
    run('preview');
    if (count() !== '0') throw new Error('Preview wrote to the catalog');
    run('apply');
    query("UPDATE nexora.courses SET title = 'UX con título editorial' WHERE title = 'Fundamentos de UX/UI';");
    run('apply');
    if (count() !== '6') throw new Error('Expected exactly six courses after replay');
    const details = query(`
      SELECT count(DISTINCT m.id), count(*) FILTER (WHERE l.kind = 'text'),
             count(*) FILTER (WHERE l.kind = 'exercise' AND l.prerequisite_key = 'unidad-15'
                AND jsonb_array_length(l.exercise->'questions') = 12 AND l.exercise->>'passingScorePercent' = '83'),
             count(*) FILTER (WHERE c.status <> 'draft')
      FROM nexora.courses c JOIN nexora.course_revisions r ON r.course_id = c.id
      JOIN nexora.revision_modules m ON m.revision_id = r.id
      JOIN nexora.revision_lessons l ON l.module_id = m.id
      WHERE c.title = 'UX con título editorial';
    `).stdout.trim();
    if (details !== '5|15|1|0') throw new Error('Unexpected imported UX/UI syllabus or editorial state');
  } finally {
    unlinkSync(fileUrl);
  }
}

let networkCreated = false;
try {
  docker(['network', 'create', '--label', 'nexora.ci=' + namespace, namespace]);
  networkCreated = true;
  start(database, '127.0.0.1::5432', 'public.ecr.aws/supabase/postgres:17.11.0.004',
    { POSTGRES_PASSWORD: secret() }, 'postgres');
  const dbEndpoint = docker(['port', database, '5432/tcp']).stdout.trim();
  if (!/^127\.0\.0\.1:\d+$/.test(dbEndpoint)) throw new Error('Expected a loopback PostgreSQL port');
  await waitFor('PostgreSQL and auth schema', () =>
    query("SELECT to_regclass('auth.users') IS NOT NULL;", true).stdout.trim() === 't' &&
    docker(['exec', database, 'pg_isready', '-h', '127.0.0.1', '-U', 'postgres'], { expectFailure: true }).status === 0);
  const roles = readFileSync(new URL('../local/roles.sql', import.meta.url), 'utf8');
  query(roles);
  const passwords = Object.fromEntries(['app_runtime', 'app_migrator', 'app_platform', 'supabase_auth_admin']
    .map(role => [role, secret()]));
  query(Object.entries(passwords).map(([role, password]) => "ALTER ROLE " + role + " PASSWORD '" + password + "';").join('\n'));
  // The issuer must be known before GoTrue starts. GitHub provides a fresh runner for the job.
  const issuer = 'http://127.0.0.1:' + (emailSmoke ? 55722 : 55721);
  const inbox = emailSmoke ? startMail() : null;
  const authSecret = secret();
  const { privateKey } = generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
  const jwtKey = { ...privateKey.export({ format: 'jwk' }), kid: randomUUID(), alg: 'ES256',
    use: 'sig', key_ops: ['sign', 'verify'], ext: true };
  start(auth, issuer.replace('http://', '') + ':9999', 'public.ecr.aws/supabase/gotrue:v2.197.0', {
    GOTRUE_DB_DRIVER: 'postgres',
    GOTRUE_DB_DATABASE_URL: 'postgres://supabase_auth_admin:' + passwords.supabase_auth_admin + '@postgres:5432/postgres?sslmode=disable',
    GOTRUE_API_HOST: '0.0.0.0', GOTRUE_API_PORT: '9999', API_EXTERNAL_URL: issuer, GOTRUE_SITE_URL: issuer,
    GOTRUE_JWT_ISSUER: issuer, GOTRUE_JWT_AUD: 'authenticated', GOTRUE_JWT_DEFAULT_GROUP_NAME: 'authenticated',
    GOTRUE_JWT_SECRET: authSecret, GOTRUE_JWT_KEYS: JSON.stringify([jwtKey]), GOTRUE_JWT_VALID_METHODS: 'ES256,HS256',
    GOTRUE_EXTERNAL_EMAIL_ENABLED: 'true', GOTRUE_MAILER_AUTOCONFIRM: 'true', GOTRUE_DISABLE_SIGNUP: 'false',
    GOTRUE_MFA_TOTP_ENROLL_ENABLED: 'true', GOTRUE_MFA_TOTP_VERIFY_ENABLED: 'true',
    ...(emailSmoke ? {
      GOTRUE_SITE_URL: 'http://127.0.0.1:8083', GOTRUE_URI_ALLOW_LIST: callback,
      GOTRUE_MAILER_AUTOCONFIRM: 'false', GOTRUE_SMTP_HOST: 'mail', GOTRUE_SMTP_PORT: '1025',
      GOTRUE_SMTP_ADMIN_EMAIL: 'auth@qa.example', GOTRUE_SMTP_MAX_FREQUENCY: '1s', GOTRUE_RATE_LIMIT_EMAIL_SENT: '100',
      GOTRUE_JWT_ADMIN_ROLES: 'service_role', GOTRUE_MAILER_TEMPLATES_CONFIRMATION: 'http://templates:8080/confirmation',
      GOTRUE_MAILER_TEMPLATES_INVITE: 'http://templates:8080/invite', GOTRUE_MAILER_TEMPLATES_RECOVERY: 'http://templates:8080/recovery',
      GOTRUE_MAILER_TEMPLATES_MAGIC_LINK: 'http://templates:8080/magic',
    } : {}),
  }, 'auth');
  await waitFor('GoTrue', async () => {
    try {
      const res = await fetch(issuer + '/.well-known/jwks.json', { signal: AbortSignal.timeout(1_500) });
      return res.ok && (await res.json()).keys.some(key => key.alg === 'ES256');
    } catch { return false; }
  });
  const jdbc = 'jdbc:postgresql://' + dbEndpoint + '/postgres';
  const env = { ...cleanEnv, FLYWAY_URL: jdbc, FLYWAY_USER: 'app_migrator', FLYWAY_PASSWORD: passwords.app_migrator,
    FLYWAY_SSL_MODE: 'disable', NEXORA_RUNTIME_JDBC_URL: jdbc, NEXORA_RUNTIME_USER: 'app_runtime',
    NEXORA_RUNTIME_PASSWORD: passwords.app_runtime, NEXORA_PLATFORM_PASSWORD: passwords.app_platform };
  gradle(['migrate'], env);
  query(readFileSync(new URL('../hosted/prepare-account-auth.sql', import.meta.url), 'utf8'));
  verifyAccountAdministration();
  if (emailSmoke) {
    await runAccountEmailSmoke(env, issuer, inbox, authSecret);
  } else {
    gradle(['-Dnexora.test.localPostgres=true', '-Dnexora.test.localAuth=true', '-Dnexora.test.localCourses=true',
      '-Dnexora.test.localAuthUrl=' + issuer, '-Dnexora.test.localPostgresUrl=' + jdbc, 'clean', 'test'], env);
    assertExecutedTests();
    verifyAndroidCatalog(env);
  }
} finally {
  for (const name of owned.reverse()) {
    docker(['rm', '-f', '-v', name], { expectFailure: true });
  }
  if (networkCreated) docker(['network', 'rm', namespace], { expectFailure: true });
}

import { generateKeyPairSync, randomBytes, randomUUID } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { readdirSync, readFileSync, unlinkSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { setTimeout as delay } from 'node:timers/promises';

const root = fileURLToPath(new URL('../..', import.meta.url));
const namespace = 'nexora-ci-' + randomUUID();
const database = namespace + '-db';
const auth = namespace + '-auth';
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

function start(name, port, image, settings, alias) {
  const bindings = Object.keys(settings).flatMap(key => ['--env', key]);
  docker(['run', '-d', '--name', name, '--label', 'nexora.ci=' + namespace, '--network', namespace,
    '--network-alias', alias, '-p', port, ...bindings, image], { env: { ...cleanEnv, ...settings } });
  owned.push(name);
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
  const issuer = 'http://127.0.0.1:55721';
  const { privateKey } = generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
  const jwtKey = { ...privateKey.export({ format: 'jwk' }), kid: randomUUID(), alg: 'ES256',
    use: 'sig', key_ops: ['sign', 'verify'], ext: true };
  start(auth, '127.0.0.1:55721:9999', 'public.ecr.aws/supabase/gotrue:v2.197.0', {
    GOTRUE_DB_DRIVER: 'postgres',
    GOTRUE_DB_DATABASE_URL: 'postgres://supabase_auth_admin:' + passwords.supabase_auth_admin + '@postgres:5432/postgres?sslmode=disable',
    GOTRUE_API_HOST: '0.0.0.0', GOTRUE_API_PORT: '9999', API_EXTERNAL_URL: issuer, GOTRUE_SITE_URL: issuer,
    GOTRUE_JWT_ISSUER: issuer, GOTRUE_JWT_AUD: 'authenticated', GOTRUE_JWT_DEFAULT_GROUP_NAME: 'authenticated',
    GOTRUE_JWT_SECRET: secret(), GOTRUE_JWT_KEYS: JSON.stringify([jwtKey]), GOTRUE_JWT_VALID_METHODS: 'ES256,HS256',
    GOTRUE_EXTERNAL_EMAIL_ENABLED: 'true', GOTRUE_MAILER_AUTOCONFIRM: 'true', GOTRUE_DISABLE_SIGNUP: 'false',
    GOTRUE_MFA_TOTP_ENROLL_ENABLED: 'true', GOTRUE_MFA_TOTP_VERIFY_ENABLED: 'true',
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
  gradle(['-Dnexora.test.localPostgres=true', '-Dnexora.test.localAuth=true', '-Dnexora.test.localCourses=true',
    '-Dnexora.test.localAuthUrl=' + issuer, '-Dnexora.test.localPostgresUrl=' + jdbc, 'clean', 'test'], env);
  assertExecutedTests();
  verifyAndroidCatalog(env);
} finally {
  for (const name of owned.reverse()) {
    docker(['rm', '-f', '-v', name], { expectFailure: true });
  }
  if (networkCreated) docker(['network', 'rm', namespace], { expectFailure: true });
}

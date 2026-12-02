import { spawn } from 'node:child_process';
import { existsSync } from 'node:fs';
import { createRequire } from 'node:module';
import { delimiter, dirname, join } from 'node:path';

const env = { ...process.env };
if (process.platform === 'win32') {
  const candidates = [
    env.ANDROID_HOME,
    env.ANDROID_SDK_ROOT,
    env.LOCALAPPDATA && join(env.LOCALAPPDATA, 'Android', 'Sdk'),
  ];
  const sdk = candidates.find(path => path && existsSync(join(path, 'platform-tools', 'adb.exe')));
  if (sdk) {
    env.ANDROID_HOME = sdk;
    env.ANDROID_SDK_ROOT = sdk;
    env.Path = [join(sdk, 'emulator'), join(sdk, 'platform-tools'), env.Path ?? env.PATH].join(delimiter);
    delete env.PATH;
  }
}

const require = createRequire(import.meta.url);
const cli = join(dirname(require.resolve('expo/package.json')), 'bin', 'cli');
const expo = spawn(process.execPath, [cli, 'start', '--android', ...process.argv.slice(2)], {
  env,
  stdio: 'inherit',
});
expo.on('error', error => {
  console.error(error.message);
  process.exitCode = 1;
});
expo.on('exit', code => { process.exitCode = code ?? 1; });

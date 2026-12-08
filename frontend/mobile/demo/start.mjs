// `npm run demo` abre la app web y `npm run demo:android` la abre en el emulador,
// las dos conectadas al servidor de mentira.
import { execFile, spawn } from 'node:child_process';
import { existsSync } from 'node:fs';
import { createRequire } from 'node:module';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { startDemoServers } from './server.mjs';

const android = process.argv.includes('--android');
try {
  await startDemoServers();
} catch (error) {
  // En Android se puede aprovechar el servidor demo que ya tenga abierto la versión web.
  if (!(android && error.code === 'EADDRINUSE')) {
    console.error(error.code === 'EADDRINUSE'
      ? 'Ya hay otra copia abierta. Ciérrala (Ctrl+C en su ventana) y vuelve a probar.'
      : error.message);
    process.exit(1);
  }
}
console.log(android ? '\nModo demo en marcha. Abriendo el emulador…' : '\nModo demo en marcha. Abre http://localhost:8083');
console.log('Cualquier correo y contraseña inventados sirven. Para parar: Ctrl+C.\n');

const require = createRequire(import.meta.url);
const command = android
  // start-android.mjs localiza el SDK de Android y ya añade --android.
  ? [fileURLToPath(new URL('../start-android.mjs', import.meta.url)), '--clear']
  : [join(dirname(require.resolve('expo/package.json')), 'bin', 'cli'), 'start', '--web', '--localhost', '--port', '8083', '--clear'];
const expo = spawn(process.execPath, [...command, ...process.argv.slice(2).filter(arg => arg !== '--android')], {
  stdio: 'inherit',
  // Estas variables mandan sobre .env.local, así que el modo demo nunca toca el Supabase real.
  env: {
    ...process.env,
    EXPO_PUBLIC_API_URL: 'http://127.0.0.1:8080',
    EXPO_PUBLIC_AUTH_URL: 'http://127.0.0.1:55421',
    EXPO_PUBLIC_SUPABASE_PUBLISHABLE_KEY: '',
  },
});
// Android 17 no deja a la app usar la red local sin permiso. Con `adb reverse`, el 127.0.0.1 del
// emulador lleva a este ordenador. Se repite porque el emulador puede tardar en encenderse.
if (android) {
  const sdk = process.env.ANDROID_HOME ?? process.env.ANDROID_SDK_ROOT ?? join(process.env.LOCALAPPDATA ?? '', 'Android', 'Sdk');
  const bundled = join(sdk, 'platform-tools', process.platform === 'win32' ? 'adb.exe' : 'adb');
  const adb = existsSync(bundled) ? bundled : 'adb';
  const connect = () => [8080, 55421].forEach(port =>
    execFile(adb, ['-e', 'reverse', `tcp:${port}`, `tcp:${port}`], () => {}));
  connect();
  setInterval(connect, 3000);
}
expo.on('exit', code => process.exit(code ?? 1));

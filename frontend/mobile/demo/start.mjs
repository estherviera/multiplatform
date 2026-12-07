// `npm run demo`: arranca el servidor de mentira y abre la app web conectada a él.
import { spawn } from 'node:child_process';
import { createRequire } from 'node:module';
import { dirname, join } from 'node:path';
import { startDemoServers } from './server.mjs';

try {
  await startDemoServers();
} catch (error) {
  console.error(error.code === 'EADDRINUSE'
    ? 'Ya hay otra copia abierta. Ciérrala (Ctrl+C en su ventana) y vuelve a probar.'
    : error.message);
  process.exit(1);
}
console.log('\nModo demo en marcha. Abre http://localhost:8083');
console.log('Cualquier correo y contraseña inventados sirven. Para parar: Ctrl+C.\n');

const require = createRequire(import.meta.url);
const cli = join(dirname(require.resolve('expo/package.json')), 'bin', 'cli');
const expo = spawn(process.execPath, [cli, 'start', '--web', '--localhost', '--port', '8083', '--clear', ...process.argv.slice(2)], {
  stdio: 'inherit',
  // Estas variables mandan sobre .env.local, así que el modo demo nunca toca el Supabase real.
  env: {
    ...process.env,
    EXPO_PUBLIC_API_URL: 'http://127.0.0.1:8080',
    EXPO_PUBLIC_AUTH_URL: 'http://127.0.0.1:55421',
    EXPO_PUBLIC_SUPABASE_PUBLISHABLE_KEY: '',
  },
});
expo.on('exit', code => process.exit(code ?? 1));

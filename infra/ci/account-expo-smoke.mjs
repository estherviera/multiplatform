import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { join } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { totp } from './account-email-smoke.mjs';
import { createAuthApi, readAccountLink } from '../../frontend/mobile/src/auth.ts';

// Requires a single running Android emulator with Expo Go and the test Metro URL.
export async function verifyExpoAccounts(flow, totpSecret, directoryOnly = false) {
  const sdk = process.env.ANDROID_HOME || process.env.ANDROID_SDK_ROOT ||
    (process.platform === 'win32' && join(process.env.LOCALAPPDATA, 'Android', 'Sdk'));
  const adb = sdk ? join(sdk, 'platform-tools', process.platform === 'win32' ? 'adb.exe' : 'adb') : 'adb';
  const remoteXml = '/sdcard/nexora-account-smoke.xml';
  const auth = createAuthApi('http://127.0.0.1:55722');
  function device(...args) {
    const result = spawnSync(adb, ['-e', ...args], { encoding: 'utf8', timeout: 25_000, windowsHide: true });
    if (result.status !== 0) throw new Error('Emulator command failed: ' + args[0]);
    return result.stdout.trim();
  }
  const shell = (...args) => device('shell', ...args);
  for (const port of [8082, 18080, 55722, 8083]) device('reverse', 'tcp:' + port, 'tcp:' + port);
  const launch = () => shell('am', 'start', '-W', '-a', 'android.intent.action.VIEW', '-d', 'exp://127.0.0.1:8082', 'host.exp.exponent');

  function snapshot() {
    for (let attempt = 0; ; attempt++) {
      try {
        shell('uiautomator', 'dump', remoteXml);
        const xml = device('exec-out', 'cat', remoteXml);
        if (!xml.startsWith('<?xml')) throw new Error('Emulator did not return its accessibility tree');
        return xml;
      } catch (error) {
        if (attempt === 2) throw error;
      }
    }
  }
  function node(xml, label) {
    const matches = xml.match(/<node\b[^>]+>/g)?.filter(tag => tag.includes('content-desc="' + label + '"') || tag.includes('text="' + label + '"'));
    return matches?.find(tag => tag.includes('clickable="true"')) ?? matches?.[0];
  }
  async function find(label, attempts = 6) {
    for (let attempt = 0; attempt < attempts; attempt++) {
      const tag = node(snapshot(), label);
      if (tag) return tag;
      await delay(400);
    }
    throw new Error('Expo Go did not show ' + label);
  }
  async function tap(label) {
    const tag = await find(label);
    const bounds = /bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"/.exec(tag)?.slice(1).map(Number);
    assert.ok(bounds, 'Expected visible bounds for ' + label);
    shell('input', 'tap', String((bounds[0] + bounds[2]) >> 1), String((bounds[1] + bounds[3]) >> 1));
  }
  async function enter(label, value) {
    await tap(label);
    assert.match(value, /^[a-zA-Z0-9@.!]+$/);
    shell('input', 'text', value);
  }
  function keyboardBack() { shell('input', 'keyevent', 'KEYCODE_BACK'); }
  function scrollPage(down = true) {
    const size = /Physical size: (\d+)x(\d+)/.exec(shell('wm', 'size')).slice(1).map(Number);
    const mid = String(size[0] >> 1);
    const near = String(Math.round(size[1] * 0.25)), far = String(Math.round(size[1] * 0.53));
    shell('input', 'swipe', mid, down ? far : near, mid, down ? near : far, '350');
  }
  async function reveal(label, down = true) {
    for (let attempt = 0; attempt < 4; attempt++) {
      if (node(snapshot(), label)) return;
      scrollPage(down);
    }
    await find(label, 1);
  }
  async function signIn(email, password) {
    await tap('Iniciar sesión');
    await enter('Correo electrónico', email);
    await enter('Contraseña', password);
    // Scroll while the Android keyboard is visible to reach the submit action.
    scrollPage();
    await tap('Iniciar sesión');
    await find('Mi cuenta');
  }
  try {
    launch();
    try { await find('Iniciar sesión', 3); }
    catch {
      const current = snapshot();
      if (node(current, 'Volver') && (node(current, 'Administrar usuarios') || node(current, 'Mi cuenta'))) {
        await tap('Volver');
        if (node(snapshot(), 'Cerrar sesión')) await tap('Cerrar sesión');
      } else if (node(current, 'Cerrar sesión')) {
        await tap('Cerrar sesión');
      } else {
        shell('am', 'force-stop', 'host.exp.exponent');
        launch();
        try { await find('Iniciar sesión', 3); }
        catch { launch(); }
      }
    }
    if (!directoryOnly) await verifyCompanyAndSelfService();
    const managedEmail = directoryOnly ? 'invited@qa.example' : 'android@qa.example';
    await signIn('global@qa.example', flow.globalPass);
    await tap('Administrar usuarios');
    await find('Verifica tu identidad');
    await enter('Código de verificación', totp(totpSecret));
    keyboardBack();
    await tap('Verificar y continuar');
    await find('Nombre o correo');
    await enter('Nombre o correo', managedEmail);
    keyboardBack();
    await tap('Buscar');
    const personRow = 'Abrir ficha de ' + managedEmail + ' · ';
    await reveal(personRow + 'Activa');
    await tap(personRow + 'Activa');
    await tap('Desactivar cuenta');
    await tap('Confirmar');
    await reveal(personRow + 'Cuenta desactivada');
    await tap(personRow + 'Cuenta desactivada');
    await tap('Reactivar cuenta');
    await tap('Confirmar');
    await reveal(personRow + 'Activa');
    await reveal('Volver', false);
    await tap('Volver');
    await tap('Cerrar sesión');
    console.log('Expo Go Android global MFA, account suspension and reactivation checks passed.');
  } finally {
    shell('rm', '-f', remoteXml);
  }

  async function verifyCompanyAndSelfService() {
    await signIn('organizer@qa.example', flow.organizerPass);
    await tap('Administrar usuarios');
    await find('Academia de pruebas');
    await tap('Invitaciones');
    await find('Rol de la invitación');
    await enter('Correo de la persona invitada', 'additional@qa.example');
    await tap('Enviar invitación');
    await tap('Confirmar');
    await find('Operación completada.');
    await flow.emailLink('additional@qa.example', 'invite');
    await tap('Volver');
    await tap('Cerrar sesión');
    await signIn('invited@qa.example', flow.invitePass);
    assert.ok(!node(snapshot(), 'Administrar usuarios'), 'Customer should not see the user panel');
    await tap('Mi cuenta');
    await tap('Cambiar contraseña');
    await find('Nueva contraseña');
    await tap('Volver');
    await tap('Cerrar sesión');
    const androidEmail = 'android@qa.example';
    const password = () => 'Nexora!' + randomBytes(12).toString('hex');
    const first = password(), changed = password(), recovered = password();
    await tap('Registrarse');
    await enter('Correo electrónico', androidEmail);
    await enter('Contraseña', first);
    scrollPage();
    await tap('Registrarse');
    const confirmation = await flow.emailLink(androidEmail, 'email');
    await auth.verifyAccountLink(readAccountLink(confirmation, flow.origin));
    await reveal('Volver al catálogo', false);
    await tap('Volver al catálogo');
    await signIn(androidEmail, first);
    await tap('Mi cuenta');
    await tap('Cambiar contraseña');
    await enter('Nueva contraseña', changed);
    await enter('Repetir contraseña', changed);
    keyboardBack();
    await reveal('Guardar contraseña');
    await tap('Guardar contraseña');
    await find('Contraseña guardada. Vuelve a iniciar sesión.');
    await tap('Olvidé mi contraseña');
    await enter('Correo electrónico', androidEmail);
    scrollPage();
    await tap('Enviar enlace');
    const recoveryLink = await flow.emailLink(androidEmail, 'recovery');
    const recovery = await auth.verifyAccountLink(readAccountLink(recoveryLink, flow.origin));
    assert.ok(await auth.updatePassword(recovery.accessToken, recovered));
    await reveal('Volver al catálogo', false);
    await tap('Volver al catálogo');
    await signIn(androidEmail, recovered);
    await tap('Cerrar sesión');
    console.log('Expo Go Android registration, invitation, password change and recovery checks passed.');
  }
}

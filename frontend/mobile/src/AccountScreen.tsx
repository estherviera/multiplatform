import { useEffect, useRef, useState } from 'react';
import { ActivityIndicator, ScrollView, Text, TextInput, View } from 'react-native';
import { AccountLink, AuthSession, createAuthApi, SupabaseAccountError } from './auth';
import { ui } from './design';
import type { RunVerified } from './session';
import { OwnInvitation, Page, roleLabel, UserAdminApi } from './userAdmin';
import { AccountButton, accountStyles as styles, Pager } from './UserAdminPanel';

type AuthApi = ReturnType<typeof createAuthApi>;
type PasswordResult = (message: string) => void;

export function AccountScreen({ email, run, api, auth, onBack, onPasswordChanged }: {
  email: string; run: RunVerified; api: UserAdminApi; auth: AuthApi; onBack: () => void; onPasswordChanged: PasswordResult;
}) {
  const [changing, setChanging] = useState(false);
  const [page, setPage] = useState<Page<OwnInvitation>>();
  const [offset, setOffset] = useState(0);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [refresh, setRefresh] = useState(0);
  const [busy, setBusy] = useState(false);
  const [loading, setLoading] = useState(true);
  const [confirm, setConfirm] = useState<{ invite: OwnInvitation; accept: boolean }>();
  const mutation = useRef(false);

  useEffect(() => {
    let active = true;
    setLoading(true);
    setPage(undefined);
    api.ownInvitations(run, offset).then(result => { if (active) setPage(result); })
      .catch(() => { if (active) setError('No se pudieron cargar las invitaciones.'); })
      .finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [api, run, offset, refresh]);

  async function respond() {
    if (!confirm || mutation.current) return;
    mutation.current = true;
    setBusy(true); setError(''); setNotice('');
    try {
      const result = await api.respondInvitation(run, confirm.invite.id, confirm.accept);
      if (result !== undefined) {
        setNotice(confirm.accept ? 'Invitación aceptada.' : 'Invitación rechazada.');
        setRefresh(n => n + 1);
      }
    } catch (failure) {
      setError(failure instanceof Error ? failure.message : 'No se pudo responder a la invitación.');
    } finally { mutation.current = false; setBusy(false); setConfirm(undefined); }
  }

  return <ScrollView keyboardShouldPersistTaps="handled" contentContainerStyle={styles.layout}>
    <Text accessibilityRole="header" style={styles.title}>Mi cuenta</Text>
    <Text>{email}</Text>
    <AccountButton label="Volver" onPress={onBack} disabled={busy} />
    {changing ? <PasswordFields auth={auth} useToken={run} onComplete={onPasswordChanged} />
      : <AccountButton label="Cambiar contraseña" onPress={() => setChanging(true)} />}
    <Text accessibilityRole="header" style={styles.label}>Mis invitaciones</Text>
    {loading && <ActivityIndicator accessibilityLabel="Cargando invitaciones" />}
    {error ? <><Text accessibilityRole="alert" style={styles.error}>{error}</Text>
      <AccountButton label="Actualizar invitaciones" onPress={() => { setError(''); setRefresh(n => n + 1); }} /></> : null}
    {!!notice && <Text accessibilityLiveRegion="polite">{notice}</Text>}
    {page?.items.length === 0 && <Text>No tienes invitaciones.</Text>}
    {page?.items.map(invite => {
      const pending = invite.status === 'pending' && Date.parse(invite.expiresAt) > Date.now();
      const status = pending ? 'Pendiente' : ({ accepted: 'Aceptada', declined: 'Rechazada', revoked: 'Revocada' }[invite.status] ?? 'Caducada');
      return <View style={styles.group} key={invite.id}>
        <Text style={styles.label}>{invite.companyName || 'Invitación de empresa'}</Text>
        <Text>{roleLabel[invite.role]} · {status}</Text>
        {pending && <View style={styles.row}>
          <AccountButton label="Aceptar" disabled={busy} onPress={() => setConfirm({ invite, accept: true })} />
          <AccountButton label="Rechazar" disabled={busy} onPress={() => setConfirm({ invite, accept: false })} />
        </View>}
        {confirm?.invite.id === invite.id && <View style={styles.group}>
          <Text>{confirm.accept ? '¿Quieres aceptar el acceso a esta empresa?' : '¿Quieres rechazar esta invitación?'}</Text>
          <AccountButton label="Confirmar" disabled={busy} onPress={() => { void respond(); }} />
          <AccountButton label="Cancelar" disabled={busy} onPress={() => setConfirm(undefined)} />
        </View>}
      </View>;
    })}
    {page && <Pager offset={offset} more={page.hasMore} onChange={setOffset} />}
  </ScrollView>;
}

export function AccountCallbackScreen({ link, auth, onSignedIn, onPasswordChanged, onExit, onRetry }: {
  link: AccountLink | 'invalid'; auth: AuthApi; onSignedIn: (session: AuthSession, invite: boolean) => void;
  onPasswordChanged: PasswordResult; onExit: () => void; onRetry: () => void;
}) {
  const [session, setSession] = useState<AuthSession>();
  const [error, setError] = useState(link === 'invalid' ? 'El enlace no es válido. Puedes solicitar otro.' : '');
  const [busy, setBusy] = useState(false);
  const started = useRef(false);
  const passwordFlow = link !== 'invalid' && (link.type === 'recovery' || link.type === 'invite');

  async function verify() {
    if (link === 'invalid' || started.current) return;
    started.current = true;
    setBusy(true); setError('');
    try {
      const verified = await auth.verifyAccountLink(link);
      if (passwordFlow) setSession(verified);
      else onSignedIn(verified, link.type === 'magiclink');
    } catch (failure) {
      setError(failure instanceof Error ? failure.message : 'No se pudo verificar el enlace.');
    } finally { started.current = false; setBusy(false); }
  }

  return <ScrollView keyboardShouldPersistTaps="handled" contentContainerStyle={styles.layout}>
    <Text accessibilityRole="header" style={styles.title}>{passwordFlow ? 'Elegir nueva contraseña' : 'Confirmar acceso a Nexora'}</Text>
    {error ? <Text style={styles.error} accessibilityRole="alert">{error}</Text> : null}
    {session ? <PasswordFields auth={auth} useToken={async operation => (await operation(session.accessToken, new AbortController().signal)) ?? undefined}
      onComplete={onPasswordChanged} /> : link !== 'invalid' &&
      <AccountButton label={busy ? 'Verificando…' : 'Verificar enlace'} disabled={busy} onPress={() => { void verify(); }} />}
    {error ? <AccountButton label="Solicitar otro enlace" disabled={busy} onPress={onRetry} /> : null}
    <AccountButton label="Volver a iniciar sesión" disabled={busy} onPress={() => {
      if (session) void auth.signOut(session).catch(() => undefined);
      onExit();
    }} />
  </ScrollView>;
}

function PasswordFields({ auth, useToken, onComplete }: { auth: AuthApi; useToken: RunVerified; onComplete: PasswordResult }) {
  const [password, setPassword] = useState('');
  const [repeat, setRepeat] = useState('');
  const [nonce, setNonce] = useState('');
  const [needsCode, setNeedsCode] = useState(false);
  const [notice, setNotice] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const mutation = useRef(false);

  async function submit(sendCode = false) {
    if (mutation.current) return;
    if (!sendCode && (!password || password !== repeat)) { setError('Escribe la misma contraseña en los dos campos.'); return; }
    mutation.current = true;
    setBusy(true); setError(''); setNotice('');
    try {
      if (sendCode) {
        await useToken(async token => { await auth.reauthenticate(token); return true; });
        setNotice('Revisa tu correo para ver el código de verificación.');
      } else {
        const revoked = await useToken(token => auth.updatePassword(token, password, needsCode ? nonce : undefined));
        if (typeof revoked === 'boolean') {
          setPassword(''); setRepeat(''); setNonce('');
          onComplete(revoked ? 'Contraseña guardada. Vuelve a iniciar sesión.' :
            'Contraseña guardada. El servicio no confirmó el cierre de las demás sesiones.');
        }
      }
    } catch (failure) {
      if (failure instanceof SupabaseAccountError && failure.code === 'reauthentication_needed') setNeedsCode(true);
      setError(failure instanceof Error ? failure.message : 'No se pudo cambiar la contraseña.');
    } finally { mutation.current = false; setBusy(false); }
  }

  return <View style={styles.group}>
    <Text>Al guardar la contraseña se solicita cerrar todas las sesiones.</Text>
    <TextInput accessibilityLabel="Nueva contraseña" placeholder="Nueva contraseña" autoComplete="new-password" style={ui.input}
      secureTextEntry value={password} onChangeText={setPassword} editable={!busy} maxLength={128} />
    <TextInput accessibilityLabel="Repetir contraseña" placeholder="Repetir contraseña" autoComplete="new-password" style={ui.input}
      secureTextEntry value={repeat} onChangeText={setRepeat} editable={!busy} maxLength={128} />
    {needsCode && <>
      <AccountButton label="Enviar código" disabled={busy} onPress={() => { void submit(true); }} />
      <TextInput accessibilityLabel="Código de verificación" placeholder="Código de verificación" autoComplete="one-time-code" style={ui.input}
        keyboardType="number-pad" value={nonce} onChangeText={setNonce} editable={!busy} maxLength={12} />
    </>}
    {error ? <Text accessibilityRole="alert" style={styles.error}>{error}</Text> : null}
    {notice ? <Text accessibilityLiveRegion="polite">{notice}</Text> : null}
    <AccountButton label={busy ? 'Guardando…' : 'Guardar contraseña'} disabled={busy || (needsCode && !nonce.trim())}
      onPress={() => { void submit(); }} />
  </View>;
}

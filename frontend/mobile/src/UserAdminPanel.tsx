import { useEffect, useRef, useState } from 'react';
import { ActivityIndicator, Keyboard, Modal, Pressable, ScrollView, StyleSheet, Text, TextInput, View } from 'react-native';
import type { createAuthApi } from './auth';
import { MfaPrompt } from './CourseAdminPanel';
import { color, ui } from './design';
import type { RunVerified } from './session';
import {
  AccountRow, AccountSearch, AccountStatus, CompanyAccount, CompanyOption, CompanyRole, companyRoles, Page,
  roleLabel, UserAdminAccess, UserAdminApi, UserAdminError, userPageSize,
} from './userAdmin';

type Props = { api: UserAdminApi; access: UserAdminAccess; run: RunVerified; auth: ReturnType<typeof createAuthApi>; onBack: () => void };
type Confirmation = { label: string; detail: string; execute: () => Promise<unknown> };
const statuses: Record<string, string> = {
  active: 'Activa', unconfirmed: 'Correo sin confirmar', disabled: 'Cuenta desactivada',
  suspended: 'Membresía suspendida', invited: 'Membresía invitada', pending: 'Invitación pendiente',
  accepted: 'Aceptada', declined: 'Rechazada', revoked: 'Revocada', expired: 'Caducada',
};

export function UserAdminPanel({ api, access, run, auth, onBack }: Props) {
  const [global, setGlobal] = useState(!access.companyAvailable);
  const [token, setToken] = useState<string>();
  const [challenge, setChallenge] = useState<boolean>();
  const [companyPage, setCompanyPage] = useState<Page<CompanyOption>>();
  const [companyOffset, setCompanyOffset] = useState(0);
  const [company, setCompany] = useState<CompanyOption>();
  const [section, setSection] = useState<'users' | 'members' | 'invitations'>(access.companyAvailable ? 'members' : 'users');
  const [filter, setFilter] = useState<AccountSearch>({ search: '' });
  const [search, setSearch] = useState('');
  const [offset, setOffset] = useState(0);
  const [reload, setReload] = useState(0);
  const [rows, setRows] = useState<Page<AccountRow> | Page<CompanyAccount>>();
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [detail, setDetail] = useState<AccountRow | CompanyAccount>();
  const [role, setRole] = useState<CompanyRole>('member');
  const [inviteRole, setInviteRole] = useState<CompanyRole>('member');
  const [email, setEmail] = useState('');
  const [confirmation, setConfirmation] = useState<Confirmation>();
  const [busy, setBusy] = useState(false);
  const mutation = useRef(false);
  const directory = global && section === 'users';

  useEffect(() => {
    if (confirmation) Keyboard.dismiss();
  }, [confirmation]);

  function report(failure: unknown) {
    if (failure instanceof UserAdminError && failure.requiresMfa) {
      setChallenge(!!token);
      return;
    }
    if (global && token && failure instanceof UserAdminError && failure.status === 401) {
      setChallenge(true);
      return;
    }
    setError(failure instanceof Error ? failure.message : 'No se pudo completar la operación.');
  }

  useEffect(() => {
    let active = true;
    setCompanyPage(undefined);
    api.companies(run, global, companyOffset, token).then(page => {
      if (!active || !page) return;
      setCompanyPage(page);
      if (!global && !company && page.items.length) setCompany(page.items[0]);
    }).catch(failure => { if (active) report(failure); });
    return () => { active = false; };
  }, [api, run, global, companyOffset, token, reload]);

  useEffect(() => {
    let active = true;
    setRows(undefined);
    if (!directory && !company) { setLoading(false); return; }
    setLoading(true);
    const pending = directory ? api.users(run, { ...filter, companyId: company?.id }, offset, token)
      : api.companyRows(run, company!.id, global, section === 'invitations', offset, token);
    pending.then(page => { if (active) setRows(page); }).catch(failure => { if (active) report(failure); })
      .finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [api, run, global, directory, company, section, offset, filter, token, reload]);

  function chooseScope(next: boolean) {
    setGlobal(next); setCompany(undefined); setCompanyOffset(0); setDetail(undefined); setConfirmation(undefined);
    setSection(next ? 'users' : 'members'); setOffset(0); setError(''); setNotice(''); setChallenge(undefined);
  }
  function changeSection(next: typeof section) {
    setError(''); setNotice(''); setDetail(undefined); setConfirmation(undefined); setOffset(0); setSection(next);
  }

  async function mutate(perform: () => Promise<unknown>, success: string) {
    if (mutation.current) return;
    mutation.current = true;
    setBusy(true); setError(''); setNotice('');
    try {
      const result = await perform();
      if (result === undefined) return;
      setConfirmation(undefined);
      setDetail(undefined);
      setNotice(typeof result === 'object' && result && 'delivery' in result && result.delivery === 'failed'
        ? 'La invitación está guardada. No se pudo enviar el correo. Usa Reenviar desde la lista.' : success);
      setReload(value => value + 1);
    } catch (failure) {
      setConfirmation(undefined);
      report(failure);
    } finally { mutation.current = false; setBusy(false); }
  }

  async function open(row: AccountRow | CompanyAccount) {
    setError(''); setNotice(''); setConfirmation(undefined);
    try {
      if ('memberships' in row) {
        const account = await api.user(run, row.id, token);
        if (account) setDetail(account);
      } else {
        setRole(row.role);
        setDetail(row);
      }
    } catch (failure) { report(failure); }
  }

  function accountAction(row: AccountRow, action: 'suspend' | 'reactivate' | 'recovery') {
    const copy = {
      suspend: ['Desactivar cuenta', 'Retira el acceso de esta cuenta a Nexora en todas las empresas. El progreso y las matrículas se conservan.'],
      reactivate: ['Reactivar cuenta', 'Devuelve el acceso global. Cada membresía conserva su estado.'],
      recovery: ['Enviar recuperación', 'Se enviará un enlace al titular para que elija su contraseña.'],
    }[action];
    setConfirmation({ label: copy[0], detail: copy[1], execute: () => api.accountAction(run, row.id, action, token) });
  }

  return <ScrollView keyboardShouldPersistTaps="handled" contentContainerStyle={styles.layout}>
    <Text accessibilityRole="header" style={styles.title}>Administrar usuarios</Text>
    <AccountButton label="Volver" onPress={onBack} disabled={busy} />
    {access.companyAvailable && access.platformAvailable && <View style={styles.row}>
      <AccountButton label="Mis empresas" selected={!global} onPress={() => chooseScope(false)} disabled={busy} />
      <AccountButton label="Toda la plataforma" selected={global} onPress={() => chooseScope(true)} disabled={busy} />
    </View>}
    {challenge !== undefined && global ? <MfaPrompt auth={auth} runVerified={run} expired={challenge} onVerified={next => {
      setToken(next); setError(''); setChallenge(undefined); setReload(value => value + 1);
    }} /> : <>
      <View style={styles.group}>
        <Text style={styles.label}>Empresa</Text>
        <View style={styles.row}>
          {global && <AccountButton label="Todas las empresas" selected={!company && directory} disabled={busy}
            onPress={() => { setCompany(undefined); changeSection('users'); }} />}
          {companyPage?.items.map(option => <AccountButton key={option.id} label={option.name} selected={company?.id === option.id}
            disabled={busy} onPress={() => { setCompany(option); changeSection(global ? section : 'members'); }} />)}
        </View>
        {companyPage && <Pager offset={companyOffset} more={companyPage.hasMore} onChange={setCompanyOffset} />}
      </View>
      <View style={styles.row}>
        {global && <AccountButton label="Usuarios" selected={directory} disabled={busy} onPress={() => changeSection('users')} />}
        {company && <AccountButton label="Membresías" selected={!directory && section !== 'invitations'} disabled={busy} onPress={() => changeSection('members')} />}
        {company && <AccountButton label="Invitaciones" selected={section === 'invitations'} disabled={busy} onPress={() => changeSection('invitations')} />}
      </View>
      {directory && <View style={styles.group}>
        <TextInput accessibilityLabel="Nombre o correo" style={ui.input} value={search} onChangeText={setSearch}
          autoCapitalize="none" maxLength={100} placeholder="Nombre o correo" onSubmitEditing={() => { setFilter({ ...filter, search: search.trim() }); setOffset(0); }} />
        <AccountButton label="Buscar" onPress={() => { setFilter({ ...filter, search: search.trim() }); setOffset(0); }} />
        <RoleOptions label="Rol de empresa" value={filter.role} allowAll onChange={next => { setFilter({ ...filter, role: next }); setOffset(0); }} />
        <Text style={styles.label}>Estado de cuenta</Text>
        <View style={styles.row}>
          <AccountButton label="Todos" selected={!filter.status} onPress={() => { setFilter({ ...filter, status: undefined }); setOffset(0); }} />
          {(['active', 'unconfirmed', 'disabled'] as AccountStatus[]).map(status => <AccountButton key={status} label={statuses[status]}
            selected={filter.status === status} onPress={() => { setFilter({ ...filter, status }); setOffset(0); }} />)}
        </View>
      </View>}
      {company && section === 'invitations' && <View style={styles.group}>
        <Text accessibilityRole="header" style={styles.label}>Invitar usuario a {company.name}</Text>
        <TextInput accessibilityLabel="Correo de la persona invitada" style={ui.input} value={email} onChangeText={setEmail}
          keyboardType="email-address" autoCapitalize="none" autoCorrect={false} maxLength={254} editable={!busy} />
        <RoleOptions label="Rol de la invitación" value={inviteRole} onChange={next => next && setInviteRole(next)} />
        <AccountButton label="Enviar invitación" disabled={busy || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email.trim())} onPress={() =>
          setConfirmation({ label: 'Invitar usuario', detail: `Se invitará a ${email.trim()} a ${company.name} como ${roleLabel[inviteRole]}.`,
            execute: () => api.invite(run, company.id, global, email.trim(), inviteRole, token) })} />
      </View>}
      {error ? <Text style={styles.error} accessibilityRole="alert">{error}</Text> : null}
      {notice ? <Text accessibilityLiveRegion="polite">{notice}</Text> : null}
      {error ? <AccountButton label="Actualizar" onPress={() => { setError(''); setReload(value => value + 1); }} /> : null}
      {(confirmation || detail) && <Modal transparent animationType="fade" onRequestClose={() => {
        if (busy) return;
        if (confirmation) setConfirmation(undefined);
        else setDetail(undefined);
      }}>
        <View style={styles.scrim} accessibilityViewIsModal>
          <View style={styles.confirmDialog}>
            <ScrollView keyboardShouldPersistTaps="handled" contentContainerStyle={styles.dialogContent}>
              {confirmation ? <>
                <Text accessibilityRole="header" style={styles.title}>{confirmation.label}</Text>
                <Text>{confirmation.detail}</Text>
                <View style={styles.row}>
                  <AccountButton label={busy ? 'Guardando…' : 'Confirmar'} disabled={busy}
                    onPress={() => { void mutate(confirmation.execute, 'Operación completada.'); }} />
                  <AccountButton label="Cancelar" disabled={busy} onPress={() => setConfirmation(undefined)} />
                </View>
              </> : detail && <>
                <Text accessibilityRole="header" style={styles.label}>{detail.displayName || detail.email || 'Ficha de usuario'}</Text>
                {detail.email && detail.email !== detail.displayName ? <Text>{detail.email}</Text> : null}
                {'memberships' in detail ? <>
                  <Text>{statuses[detail.status]}</Text>
                  {detail.memberships.map(item => <Text key={item.companyId}>{item.companyName} · {roleLabel[item.role]} · {statuses[item.status]}</Text>)}
                  {detail.memberships.length === 0 && <Text>Sin membresías.</Text>}
                  <View style={styles.row}>
                    {detail.status === 'active' && <AccountButton label="Enviar recuperación" disabled={busy} onPress={() => accountAction(detail, 'recovery')} />}
                    <AccountButton label={detail.status === 'disabled' ? 'Reactivar cuenta' : 'Desactivar cuenta'} disabled={busy}
                      onPress={() => accountAction(detail, detail.status === 'disabled' ? 'reactivate' : 'suspend')} />
                  </View>
                </> : company && <>
                  <Text>{statuses[detail.status]}{detail.disabled ? ' · Cuenta desactivada' : ''}</Text>
                  {section === 'invitations' && detail.status === 'pending' && <View style={styles.row}>
                    <AccountButton label="Reenviar" disabled={busy} onPress={() => setConfirmation({ label: 'Reenviar invitación',
                      detail: 'Se volverá a solicitar el envío del correo.', execute: () => api.invitationAction(run, company.id, global, detail.id, 'resend', token) })} />
                    <AccountButton label="Revocar" disabled={busy} onPress={() => setConfirmation({ label: 'Revocar invitación',
                      detail: 'La persona perderá la posibilidad de aceptar esta invitación.', execute: () => api.invitationAction(run, company.id, global, detail.id, 'revoke', token) })} />
                  </View>}
                  {section === 'members' && !global && ['active', 'suspended'].includes(detail.status) && <>
                    <RoleOptions label="Rol de la membresía" value={role} onChange={next => next && setRole(next)} />
                    <AccountButton label="Cambiar rol" disabled={busy || role === detail.role} onPress={() => setConfirmation({ label: 'Cambiar rol',
                      detail: `Los permisos de esta persona en ${company.name} pasarán a ser los de ${roleLabel[role]}.`,
                      execute: () => api.membershipAction(run, company.id, detail.userId, 'role', role) })} />
                    <AccountButton label={detail.status === 'active' ? 'Suspender membresía' : 'Reactivar membresía'} disabled={busy}
                      onPress={() => {
                        const suspend = detail.status === 'active';
                        setConfirmation({ label: suspend ? 'Suspender membresía' : 'Reactivar membresía',
                          detail: `El cambio afecta únicamente al acceso en ${company.name}.`,
                          execute: () => api.membershipAction(run, company.id, detail.userId, suspend ? 'suspend' : 'reactivate') });
                      }} />
                  </>}
                </>}
                <AccountButton label="Cerrar ficha" disabled={busy} onPress={() => { setDetail(undefined); setConfirmation(undefined); }} />
              </>}
            </ScrollView>
          </View>
        </View>
      </Modal>}
      {loading && <ActivityIndicator accessibilityLabel="Cargando usuarios" />}
      {rows?.items.map(row => <Pressable key={row.id} accessibilityRole="button" disabled={busy} style={styles.group}
        accessibilityLabel={`Abrir ficha de ${row.email || row.displayName || 'usuario'} · ${statuses[row.status]}`} onPress={() => { void open(row); }}>
        <Text style={styles.label}>{row.displayName || row.email || 'Usuario de Nexora'}</Text>
        <Text>{row.email} · {statuses[row.status]}{'disabled' in row && row.disabled ? ' · Cuenta desactivada' : ''}</Text>
      </Pressable>)}
      {rows?.items.length === 0 && <Text>No hay resultados.</Text>}
      {!global && !company && companyPage && <Text>Elige una empresa que administres.</Text>}
      {rows && <Pager offset={offset} more={rows.hasMore} onChange={next => { setDetail(undefined); setConfirmation(undefined); setOffset(next); }} />}
    </>}
  </ScrollView>;
}

function RoleOptions({ label, value, onChange, allowAll }: {
  label: string; value?: CompanyRole; onChange: (role?: CompanyRole) => void; allowAll?: boolean;
}) {
  return <View style={styles.group}>
    <Text style={styles.label}>{label}</Text>
    <View style={styles.row}>
      {allowAll && <AccountButton label="Todos los roles" selected={!value} onPress={() => onChange()} />}
      {companyRoles.map(role => <AccountButton key={role} label={roleLabel[role]} selected={role === value} onPress={() => onChange(role)} />)}
    </View>
  </View>;
}

export function Pager({ offset, more, onChange }: { offset: number; more: boolean; onChange: (value: number) => void }) {
  if (!offset && !more) return null;
  return <View style={styles.row}>
    <AccountButton label="Anterior" disabled={!offset} onPress={() => onChange(Math.max(0, offset - userPageSize))} />
    <AccountButton label="Siguiente" disabled={!more || offset >= 10_000} onPress={() => onChange(offset + userPageSize)} />
  </View>;
}

export function AccountButton({ label, disabled, selected, onPress }: { label: string; disabled?: boolean; selected?: boolean; onPress: () => void }) {
  return <Pressable accessibilityRole="button" accessibilityState={{ disabled, selected }} disabled={disabled}
    onPress={onPress} style={({ pressed }) => [styles.button, selected && styles.selected, pressed && ui.press, disabled && ui.disabled]}>
    <Text style={[styles.label, selected && styles.selectedText]}>{label}</Text>
  </Pressable>;
}

export const accountStyles = StyleSheet.create({
  layout: { width: '100%', maxWidth: 850, alignSelf: 'center', padding: 18, gap: 12, paddingBottom: 52 },
  title: { color: color.ink, fontSize: 24, fontWeight: '700' },
  label: { color: color.ink, fontWeight: '600' },
  group: { gap: 8, padding: 12, borderWidth: 1, borderColor: color.rule, borderRadius: 8 },
  row: { flexDirection: 'row', flexWrap: 'wrap', gap: 8 },
  button: { minHeight: 44, justifyContent: 'center', paddingVertical: 8, paddingHorizontal: 12, borderWidth: 1, borderColor: color.accent, borderRadius: 7 },
  selected: { backgroundColor: color.accent },
  selectedText: { color: '#fff' },
  error: { color: color.danger },
  scrim: { flex: 1, justifyContent: 'center', alignItems: 'center', padding: 18, backgroundColor: color.scrim },
  confirmDialog: { width: '100%', maxWidth: 480, maxHeight: '90%', borderRadius: 8, backgroundColor: color.paper },
  dialogContent: { padding: 18, gap: 12 },
});
const styles = accountStyles;

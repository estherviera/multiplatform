import { useCallback, useEffect, useRef, useState } from 'react';
import { ActivityIndicator, Pressable, ScrollView, StyleSheet, Text, TextInput, useWindowDimensions, View } from 'react-native';
import { Ionicons } from '@expo/vector-icons';
import type { createAuthApi, TotpFactor } from './auth';
import { type AdminCompany, type AdminCourse, type AdminCoursePage, type CourseAdminApi, CourseAdminError, type CourseEdit, type Page, type Scope } from './courseAdmin';
import { type CatalogTaxonomy, formatCoursePrice, MAX_OFFSET } from './catalog';
import type { RunVerified } from './session';
import { CourseAdminEditor } from './CourseAdminEditor';
import { AdminButton, messageOf } from './CourseAdminControls';
import { color, displayFont, ui } from './design';
import type { LessonMediaApi } from './lessonMedia';


type Props = {
  api: CourseAdminApi;
  media: LessonMediaApi;
  auth: ReturnType<typeof createAuthApi>;
  getTaxonomy: (signal?: AbortSignal) => Promise<CatalogTaxonomy>;
  runVerified: RunVerified;
};
type CourseList = { kind: 'loading' } | { kind: 'ready'; page: AdminCoursePage } |
  { kind: 'error'; message: string } | { kind: 'mfa'; expired: boolean };
type Editor = { kind: 'new' } | { kind: 'existing'; item: AdminCourse };

const statusLabel = { draft: 'Borrador', published: 'Publicado', archived: 'Archivado' };
const visibilityLabel = { public: 'Público', private: 'Privado', unlisted: 'No listado' };

export function CourseAdminPanel({ api, media, auth, getTaxonomy, runVerified }: Props) {
  const { width } = useWindowDimensions();
  const wide = width >= 1150;
  const [scope, setScope] = useState<Scope>('staff');
  const [platformAvailable, setPlatformAvailable] = useState(false);
  const [list, setList] = useState<CourseList>({ kind: 'loading' });
  const [companies, setCompanies] = useState<Page<AdminCompany>>();
  const [companyError, setCompanyError] = useState('');
  const [companyPage, setCompanyPage] = useState(0);
  const [companyId, setCompanyId] = useState<string>();
  const [input, setInput] = useState('');
  const [search, setSearch] = useState('');
  const [offset, setOffset] = useState(0);
  const [refresh, setRefresh] = useState(0);
  const [editor, setEditor] = useState<Editor>();
  const [notice, setNotice] = useState('');
  const [busy, setBusy] = useState(false);
  const [elevated, setElevated] = useState<string>();
  const inFlight = useRef(false);
  const getTrainers = useCallback((id: string, pageOffset: number) =>
    runVerified((token, signal) => api.trainers(id, { token, signal }, pageOffset)), [api, runVerified]);
  const getRevision = useCallback(async (item: AdminCourse, number?: number) => {
    try {
      const read = await runVerified(async (token, signal) => {
        const result = await api.revision(scope, item, { token: scope === 'platform' ? elevated ?? token : token, signal }, number);
        if (scope === 'platform' && elevated && result === null) {
          throw new CourseAdminError(403, 'mfa_reauthentication_required');
        }
        return result === null ? null : { revision: result };
      });
      return read ? read.revision : null;
    } catch (error) {
      if (error instanceof CourseAdminError && error.requiresMfa) {
        setEditor(undefined);
        setList({ kind: 'mfa', expired: error.code === 'mfa_reauthentication_required' });
        setNotice('Verifica de nuevo tu identidad para continuar.');
        return null;
      }
      throw error;
    }
  }, [api, runVerified, scope, elevated]);

  useEffect(() => {
    let current = true;
    setCompanyError('');
    runVerified((token, signal) => api.companies({ token, signal }, companyPage)).then(result => {
      if (current && result) setCompanies(result);
    }).catch(() => { if (current) setCompanyError('No se pudieron cargar las empresas.'); });
    return () => { current = false; };
  }, [api, runVerified, companyPage, refresh]);

  useEffect(() => {
    let current = true;
    setList({ kind: 'loading' });
    runVerified(async (token, signal) => {
      const result = await api.list(scope, { token: scope === 'platform' ? elevated ?? token : token, signal },
        offset, scope === 'staff' ? companyId : undefined, search);
      if (scope === 'platform' && elevated && result === null) throw new CourseAdminError(403, 'mfa_reauthentication_required');
      return result;
    }).then(result => {
      if (!current || !result) return;
      if (scope === 'staff') setPlatformAvailable(result.platformAvailable);
      setList({ kind: 'ready', page: result });
    }).catch(error => {
      if (!current) return;
      setList(error instanceof CourseAdminError && error.requiresMfa
        ? { kind: 'mfa', expired: error.code === 'mfa_reauthentication_required' }
        : { kind: 'error', message: messageOf(error) });
    });
    return () => { current = false; };
  }, [api, runVerified, scope, elevated, offset, companyId, search, refresh]);

  function changeScope(next: Scope) {
    setEditor(undefined);
    setNotice('');
    setScope(next);
    setInput('');
    setSearch('');
    setCompanyId(undefined);
    setOffset(0);
    setList({ kind: 'loading' });
    if (next === 'staff') setElevated(undefined);
  }

  function searchCourses() {
    if (input.trim() === search) return;
    setEditor(undefined);
    setOffset(0);
    setSearch(input.trim());
    setList({ kind: 'loading' });
  }

  function filterCompany(id?: string) {
    if (companyId === id) return;
    setEditor(undefined);
    setCompanyId(id);
    setOffset(0);
    setList({ kind: 'loading' });
  }

  async function save(change: CourseEdit | { kind: 'create'; companyId: string; title: string }) {
    if (inFlight.current) return;
    inFlight.current = true;
    setBusy(true);
    setNotice('');
    try {
      const result = await runVerified(async (token, signal) => {
        if (change.kind === 'create') return api.create(change.companyId, change.title, { token, signal });
        if (editor?.kind !== 'existing') return true;
        const authorized = scope === 'platform' ? elevated ?? token : token;
        const saved = await api.change(scope, editor.item, change, { token: authorized, signal });
        if (scope === 'platform' && elevated && saved === null) throw new CourseAdminError(403, 'mfa_reauthentication_required');
        return saved;
      });
      if (result !== true) return;
      setNotice(change.kind === 'archive' ? 'Curso archivado.' : 'Cambios guardados.');
      setEditor(undefined);
      setRefresh(value => value + 1);
    } catch (error) {
      if (error instanceof CourseAdminError && error.requiresMfa) {
        setEditor(undefined);
        setList({ kind: 'mfa', expired: error.code === 'mfa_reauthentication_required' });
        setNotice('Verifica de nuevo tu identidad para continuar.');
        return;
      }
      if (error instanceof CourseAdminError && (error.status === 403 || error.status === 404)) {
        setEditor(undefined);
        setRefresh(value => value + 1);
      }
      throw error;
    } finally {
      inFlight.current = false;
      setBusy(false);
    }
  }

  const createCompanies = companies?.items.filter(item => item.role === 'trainer') ?? [];
  const page = list.kind === 'ready' ? list.page : undefined;
  const selected = editor?.kind === 'existing' ? editor.item : undefined;
  return (
    <ScrollView style={styles.scroll} contentContainerStyle={styles.container} keyboardShouldPersistTaps="handled">
      <View style={styles.banner}>
        <View style={styles.bannerCopy}>
          <Text style={styles.bannerTitle} accessibilityRole="header">Administración de cursos</Text>
          <Text style={styles.bannerText}>{scope === 'platform' ? 'Cursos de todas las empresas' : 'Cursos de tus empresas y asignaciones'}</Text>
        </View>
        {scope === 'staff' && createCompanies.length > 0 && (
          <AdminButton label="Nuevo curso" icon="add-outline" disabled={busy} onPress={() => setEditor({ kind: 'new' })} />
        )}
      </View>
      {platformAvailable && <View style={styles.row}>
        <AdminButton label="Mis empresas y asignaciones" selected={scope === 'staff'} disabled={busy}
          onPress={() => { if (scope !== 'staff') changeScope('staff'); }} secondary />
        <AdminButton label="Toda la plataforma" icon="shield-checkmark-outline" selected={scope === 'platform'} disabled={busy}
          onPress={() => { if (scope !== 'platform') changeScope('platform'); }} secondary />
      </View>}
      {scope === 'staff' && page && !page.platformAvailable && (
        <Text style={styles.muted}>Esta sesión no tiene acceso a Toda la plataforma.</Text>
      )}
      {notice !== '' && <Text style={styles.notice} accessibilityLiveRegion="polite">{notice}</Text>}
      {scope === 'staff' && companyError !== '' && (
        <View style={styles.row}><Text style={styles.muted}>{companyError}</Text>
          <AdminButton label="Reintentar" disabled={busy} secondary onPress={() => setRefresh(value => value + 1)} /></View>
      )}
      {list.kind === 'mfa' ? (
        <MfaPrompt auth={auth} runVerified={runVerified} expired={list.expired} onVerified={token => {
          setNotice('');
          setElevated(token);
          setRefresh(value => value + 1);
        }} />
      ) : (
        <View style={[styles.workspace, wide && styles.wide]}>
          <View style={styles.main}>
            <View style={styles.filters}>
              <View style={styles.row}>
                <TextInput value={input} onChangeText={setInput} onSubmitEditing={searchCourses} returnKeyType="search"
                  placeholder="Buscar curso o empresa" placeholderTextColor={color.muted} maxLength={100}
                  accessibilityLabel="Buscar curso o empresa" style={[styles.input, styles.search]} />
                <AdminButton label="Buscar" disabled={busy} icon="search-outline" secondary onPress={searchCourses} />
              </View>
              {scope === 'staff' && companies && (companies.items.length > 0 || companyPage > 0 || companies.hasMore) && (
                <View style={styles.row}>
                  <AdminButton label="Todas mis empresas" selected={!companyId} disabled={busy} secondary onPress={() => filterCompany()} />
                  {companies.items.map(item => (
                    <AdminButton key={item.id} label={item.name} selected={companyId === item.id} disabled={busy}
                      secondary onPress={() => filterCompany(item.id)} />
                  ))}
                  {companyPage > 0 && <AdminButton label="Empresas anteriores" secondary
                    disabled={busy} onPress={() => setCompanyPage(value => Math.max(0, value - companies.limit))} />}
                  {companies.hasMore && companyPage + companies.limit <= MAX_OFFSET && (
                    <AdminButton label="Más empresas" secondary disabled={busy} onPress={() => setCompanyPage(value => value + companies.limit)} />
                  )}
                </View>
              )}
            </View>
            <View style={styles.table}>
              <View style={styles.tableHeader}><Text style={styles.heading}>Cursos</Text>
                <AdminButton label="Actualizar" icon="refresh-outline" secondary disabled={busy}
                  onPress={() => { setEditor(undefined); setRefresh(value => value + 1); }} /></View>
              {list.kind === 'loading' && <ActivityIndicator style={styles.spinner} color={color.accent} accessibilityLabel="Cargando cursos" />}
              {list.kind === 'error' && <Text style={styles.inlineError} accessibilityLiveRegion="polite">{list.message}</Text>}
              {page?.items.length === 0 && <Text style={styles.empty}>
                {scope === 'staff' && page.staffAccess === false
                  ? 'Tu cuenta no tiene un rol activo de administrador de empresa o formador.'
                  : search ? 'No hay resultados para la búsqueda.' : 'No hay cursos disponibles en este ámbito.'}
              </Text>}
              {page?.items.map(item => {
                const current = item.id === selected?.id;
                return (
                  <Pressable key={item.id} accessibilityRole="button" accessibilityState={{ selected: current, disabled: busy }}
                    disabled={busy} onPress={() => { setNotice(''); setEditor({ kind: 'existing', item }); }}
                    style={({ pressed }) => [styles.course, current && styles.activeCourse, pressed && ui.press]}>
                    <View style={styles.courseIcon}><Ionicons name="book-outline" color={color.accent} size={19} /></View>
                    <View style={styles.courseCopy}>
                      <Text style={styles.courseName}>{item.title}</Text>
                      <Text style={styles.muted}>{item.companyName} · {visibilityLabel[item.visibility]} · {formatCoursePrice(item.priceMinor, item.currency)}</Text>
                    </View>
                    <Text style={[styles.state, item.status === 'published' && styles.published]}>{statusLabel[item.status]}</Text>
                    <Ionicons name="chevron-forward" color={color.muted} size={17} />
                  </Pressable>
                );
              })}
              {page && (page.hasMore || page.offset > 0) && <View style={styles.pager}>
                <AdminButton label="Anterior" secondary disabled={busy || page.offset === 0} onPress={() => {
                  setEditor(undefined); setOffset(Math.max(0, page.offset - page.limit));
                }} />
                <Text style={styles.muted}>Página {Math.floor(page.offset / page.limit) + 1}</Text>
                <AdminButton label="Siguiente" secondary disabled={busy || !page.hasMore || page.offset + page.limit > MAX_OFFSET} onPress={() => {
                  setEditor(undefined); setOffset(page.offset + page.limit);
                }} />
              </View>}
            </View>
          </View>
          {editor && (
            <CourseAdminEditor key={editor.kind === 'new' ? 'new' : editor.item.id} item={selected}
              createCompanies={createCompanies} initialCompanyId={companyId} getTaxonomy={getTaxonomy}
              getTrainers={getTrainers} getRevision={getRevision}
              media={scope === 'staff' ? media : undefined} runVerified={runVerified}
              onMediaBusyChange={setBusy}
              onClose={() => setEditor(undefined)} onSave={save} busy={busy} />
          )}
        </View>
      )}
    </ScrollView>
  );
}

export function MfaPrompt({ auth, runVerified, onVerified, expired }: Pick<Props, 'auth' | 'runVerified'> & {
  onVerified: (token: string) => void;
  expired: boolean;
}) {
  const [factors, setFactors] = useState<TotpFactor[]>();
  const [factorId, setFactorId] = useState('');
  const [code, setCode] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [retry, setRetry] = useState(0);
  useEffect(() => {
    let current = true;
    setError('');
    setFactors(undefined);
    runVerified((token, signal) => auth.totpFactors(token, signal)).then(result => {
      if (current && result) {
        setFactors(result);
        setFactorId(result[0]?.id ?? '');
      }
    }).catch(error => { if (current) { setFactors([]); setError(messageOf(error)); } });
    return () => { current = false; };
  }, [auth, runVerified, retry]);

  async function verify() {
    if (busy) return;
    setError('');
    setBusy(true);
    try {
      const token = await runVerified((access, signal) => auth.verifyTotp(access, factorId, code, signal));
      if (token) onVerified(token);
    } catch (error) {
      setError(messageOf(error));
    } finally {
      setCode('');
      setBusy(false);
    }
  }
  return <View style={styles.mfa}>
    <Text style={styles.heading} accessibilityRole="header">Verifica tu identidad</Text>
    <Text style={styles.muted}>{expired
      ? 'La verificación anterior ya no es válida. Introduce un código nuevo de tu autenticador.'
      : 'La vista de plataforma requiere un código reciente de tu autenticador.'}</Text>
    {!factors ? <ActivityIndicator color={color.accent} /> : factors.length ? <>
      {factors.length > 1 && <View style={styles.row}>{factors.map((item, index) => (
        <AdminButton key={item.id} label={item.label + ' ' + (index + 1)} selected={item.id === factorId}
          secondary disabled={busy} onPress={() => setFactorId(item.id)} />
      ))}</View>}
      <TextInput accessibilityLabel="Código de verificación" value={code}
        onChangeText={text => setCode(text.replace(/[^0-9]/g, ''))} placeholder="Código de seis dígitos"
        placeholderTextColor={color.muted} autoComplete="one-time-code" keyboardType="number-pad" maxLength={6} style={styles.input} />
      <AdminButton label={busy ? 'Verificando…' : 'Verificar y continuar'} disabled={busy || code.length !== 6} onPress={() => void verify()} />
    </> : !error && <Text style={styles.muted}>Configura un factor TOTP verificado para esta cuenta de Supabase.</Text>}
    {error !== '' && <Text accessibilityLiveRegion="polite" style={styles.error}>{error}</Text>}
    {factors?.length === 0 && error !== '' && <AdminButton label="Reintentar" secondary onPress={() => setRetry(value => value + 1)} />}
  </View>;
}

const styles = StyleSheet.create({
  scroll: { flex: 1, backgroundColor: color.canvas },
  container: { width: '100%', maxWidth: 1240, alignSelf: 'center', padding: 16, paddingBottom: 40, gap: 16 },
  banner: { flexDirection: 'row', flexWrap: 'wrap', gap: 12, alignItems: 'center', justifyContent: 'space-between',
    paddingVertical: 18, borderBottomWidth: 3, borderBottomColor: color.accent },
  bannerCopy: { gap: 6, flexShrink: 1 },
  bannerTitle: { color: color.ink, fontFamily: displayFont, fontSize: 38, letterSpacing: -1 },
  bannerText: { color: color.muted, fontSize: 15 },
  workspace: { gap: 16 },
  wide: { flexDirection: 'row', alignItems: 'flex-start' },
  main: { flex: 1, minWidth: 0, gap: 14, width: '100%' },
  row: { flexDirection: 'row', flexWrap: 'wrap', gap: 8, alignItems: 'center' },
  filters: { gap: 10 },
  input: ui.input,
  search: { flex: 1, minWidth: 140 },
  table: { backgroundColor: color.paper, borderWidth: 1, borderColor: color.rule },
  tableHeader: { padding: 13, flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 8 },
  heading: { color: color.ink, fontFamily: displayFont, fontSize: 25 },
  course: { paddingHorizontal: 12, paddingVertical: 11, minHeight: 66, borderTopWidth: 1, borderTopColor: color.rule,
    flexDirection: 'row', alignItems: 'center', gap: 9, borderLeftWidth: 3, borderLeftColor: 'transparent' },
  activeCourse: { backgroundColor: color.tint, borderLeftColor: color.accent },
  courseIcon: { width: 35, height: 35, borderRadius: 5, backgroundColor: color.tint, justifyContent: 'center', alignItems: 'center' },
  courseCopy: { flex: 1, minWidth: 0, gap: 3 },
  courseName: { color: color.ink, fontSize: 16, fontWeight: '700' },
  muted: { color: color.muted, fontSize: 14, lineHeight: 20, flexShrink: 1 },
  state: { color: color.ink, fontSize: 12, fontWeight: '700', paddingHorizontal: 7, paddingVertical: 4, borderRadius: 5, backgroundColor: color.canvas },
  published: { backgroundColor: color.tint, color: color.accent },
  empty: { padding: 18, color: color.muted },
  pager: { padding: 12, flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', justifyContent: 'space-between', gap: 8 },
  notice: { backgroundColor: color.tint, color: color.accent, borderLeftWidth: 3, borderColor: color.accent, padding: 11 },
  error: { color: color.danger },
  inlineError: { color: color.danger, padding: 14 },
  spinner: { margin: 20 },
  mfa: { maxWidth: 520, width: '100%', gap: 12, backgroundColor: color.paper,
    borderTopColor: color.gold, borderTopWidth: 4, padding: 20 },
});

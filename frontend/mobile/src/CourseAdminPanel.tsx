import { useCallback, useEffect, useRef, useState } from 'react';
import { ActivityIndicator, Pressable, ScrollView, StyleSheet, Text, TextInput, useWindowDimensions, View } from 'react-native';
import { Ionicons } from '@expo/vector-icons';
import type { createAuthApi, TotpFactor } from './auth';
import { type AdminCompany, type AdminCourse, type AdminCoursePage, type CourseAdminApi, CourseAdminError, type CourseEdit, type Page, type Scope } from './courseAdmin';
import { type CatalogTaxonomy, formatCoursePrice, MAX_OFFSET } from './catalog';
import type { RunVerified } from './session';
import { CourseAdminEditor } from './CourseAdminEditor';
import { AdminButton, messageOf } from './CourseAdminControls';

const ink = '#201632';
const muted = '#625574';
const purple = '#6428CC';

type Props = {
  api: CourseAdminApi;
  auth: ReturnType<typeof createAuthApi>;
  getTaxonomy: (signal?: AbortSignal) => Promise<CatalogTaxonomy>;
  runVerified: RunVerified;
};
type CourseList = { kind: 'loading' } | { kind: 'ready'; page: AdminCoursePage } |
  { kind: 'error'; message: string } | { kind: 'mfa' };
type Editor = { kind: 'new' } | { kind: 'existing'; item: AdminCourse };

const statusLabel = { draft: 'Borrador', published: 'Publicado', archived: 'Archivado' };
const visibilityLabel = { public: 'Público', private: 'Privado', unlisted: 'No listado' };

export function CourseAdminPanel({ api, auth, getTaxonomy, runVerified }: Props) {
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
        ? { kind: 'mfa' } : { kind: 'error', message: messageOf(error) });
    });
    return () => { current = false; };
  }, [api, runVerified, scope, elevated, offset, companyId, search, refresh]);

  function changeScope(next: Scope) {
    setEditor(undefined);
    setNotice('');
    setScope(next);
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
        setList({ kind: 'mfa' });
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
        <AdminButton label="Mis empresas" selected={scope === 'staff'} disabled={busy}
          onPress={() => { if (scope !== 'staff') changeScope('staff'); }} secondary />
        <AdminButton label="Toda la plataforma" icon="shield-checkmark-outline" selected={scope === 'platform'} disabled={busy}
          onPress={() => { if (scope !== 'platform') changeScope('platform'); }} secondary />
      </View>}
      {notice !== '' && <Text style={styles.notice} accessibilityLiveRegion="polite">{notice}</Text>}
      {scope === 'staff' && companyError !== '' && (
        <View style={styles.row}><Text style={styles.muted}>{companyError}</Text>
          <AdminButton label="Reintentar" disabled={busy} secondary onPress={() => setRefresh(value => value + 1)} /></View>
      )}
      {list.kind === 'mfa' ? (
        <MfaPrompt auth={auth} runVerified={runVerified} onVerified={token => {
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
                  placeholder="Buscar curso o empresa" placeholderTextColor={muted} maxLength={100}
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
              {list.kind === 'loading' && <ActivityIndicator style={styles.spinner} color={purple} accessibilityLabel="Cargando cursos" />}
              {list.kind === 'error' && <Text style={styles.inlineError} accessibilityLiveRegion="polite">{list.message}</Text>}
              {page?.items.length === 0 && <Text style={styles.empty}>
                {search ? 'No hay resultados para la búsqueda.' : 'No hay cursos disponibles en este ámbito.'}
              </Text>}
              {page?.items.map(item => {
                const current = item.id === selected?.id;
                return (
                  <Pressable key={item.id} accessibilityRole="button" accessibilityState={{ selected: current, disabled: busy }}
                    disabled={busy} onPress={() => { setNotice(''); setEditor({ kind: 'existing', item }); }}
                    style={[styles.course, current && styles.activeCourse]}>
                    <View style={styles.courseIcon}><Ionicons name="book-outline" color={purple} size={19} /></View>
                    <View style={styles.courseCopy}>
                      <Text style={styles.courseName}>{item.title}</Text>
                      <Text style={styles.muted}>{item.companyName} · {visibilityLabel[item.visibility]} · {formatCoursePrice(item.priceMinor, item.currency)}</Text>
                    </View>
                    <Text style={[styles.state, item.status === 'published' && styles.published]}>{statusLabel[item.status]}</Text>
                    <Ionicons name="chevron-forward" color={muted} size={17} />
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
              getTrainers={getTrainers}
              onClose={() => setEditor(undefined)} onSave={save} busy={busy} />
          )}
        </View>
      )}
    </ScrollView>
  );
}

function MfaPrompt({ auth, runVerified, onVerified }: Pick<Props, 'auth' | 'runVerified'> & {
  onVerified: (token: string) => void;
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
    <Text style={styles.muted}>La vista de plataforma requiere un código reciente de tu autenticador.</Text>
    {!factors ? <ActivityIndicator color={purple} /> : factors.length ? <>
      {factors.length > 1 && <View style={styles.row}>{factors.map((item, index) => (
        <AdminButton key={item.id} label={item.label + ' ' + (index + 1)} selected={item.id === factorId}
          secondary disabled={busy} onPress={() => setFactorId(item.id)} />
      ))}</View>}
      <TextInput accessibilityLabel="Código de verificación" value={code}
        onChangeText={text => setCode(text.replace(/[^0-9]/g, ''))} placeholder="Código de seis dígitos"
        placeholderTextColor={muted} autoComplete="one-time-code" keyboardType="number-pad" maxLength={6} style={styles.input} />
      <AdminButton label={busy ? 'Verificando…' : 'Verificar y continuar'} disabled={busy || code.length !== 6} onPress={() => void verify()} />
    </> : !error && <Text style={styles.muted}>Configura un factor TOTP verificado para esta cuenta de Supabase.</Text>}
    {error !== '' && <Text accessibilityLiveRegion="polite" style={styles.error}>{error}</Text>}
    {factors?.length === 0 && error !== '' && <AdminButton label="Reintentar" secondary onPress={() => setRetry(value => value + 1)} />}
  </View>;
}

const styles = StyleSheet.create({
  scroll: { flex: 1, backgroundColor: '#F8F7FD' },
  container: { width: '100%', maxWidth: 1400, alignSelf: 'center', padding: 18, paddingBottom: 38, gap: 16 },
  banner: { flexDirection: 'row', flexWrap: 'wrap', gap: 14, alignItems: 'center', justifyContent: 'space-between',
    backgroundColor: '#231447', borderRadius: 18, padding: 22 },
  bannerCopy: { gap: 6, flexShrink: 1 },
  bannerTitle: { color: '#FFFFFF', fontSize: 28, fontWeight: '800', letterSpacing: -0.75 },
  bannerText: { color: '#E1D8FD', fontSize: 15 },
  workspace: { gap: 16 },
  wide: { flexDirection: 'row', alignItems: 'flex-start' },
  main: { flex: 1, minWidth: 0, gap: 14, width: '100%' },
  row: { flexDirection: 'row', flexWrap: 'wrap', gap: 8, alignItems: 'center' },
  filters: { gap: 10 },
  input: { borderWidth: 1, borderColor: '#D9CFE8', backgroundColor: '#FFFFFF', borderRadius: 10,
    color: ink, fontSize: 15, paddingHorizontal: 12, minHeight: 44 },
  search: { flex: 1, minWidth: 140 },
  table: { backgroundColor: '#FFFFFF', borderRadius: 14, borderWidth: 1, borderColor: '#E7DEF3', overflow: 'hidden' },
  tableHeader: { padding: 13, flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', gap: 8 },
  heading: { color: ink, fontSize: 19, fontWeight: '800' },
  course: { paddingHorizontal: 12, paddingVertical: 11, minHeight: 66, borderTopWidth: 1, borderTopColor: '#EFEAF6',
    flexDirection: 'row', alignItems: 'center', gap: 9 },
  activeCourse: { backgroundColor: '#F1EAFE' },
  courseIcon: { width: 35, height: 35, borderRadius: 9, backgroundColor: '#F0E7FE', justifyContent: 'center', alignItems: 'center' },
  courseCopy: { flex: 1, gap: 3 },
  courseName: { color: ink, fontSize: 15, fontWeight: '700' },
  muted: { color: muted, fontSize: 13, lineHeight: 19 },
  state: { color: '#594773', fontSize: 12, fontWeight: '700', paddingHorizontal: 7, paddingVertical: 4, borderRadius: 6, backgroundColor: '#F1ECF7' },
  published: { backgroundColor: '#E4F6EE', color: '#176341' },
  empty: { padding: 18, color: muted },
  pager: { padding: 12, flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', justifyContent: 'space-between', gap: 8 },
  notice: { backgroundColor: '#E9F7EF', color: '#155B3C', borderRadius: 9, padding: 11 },
  error: { color: '#A3213D' },
  inlineError: { color: '#A3213D', padding: 14 },
  spinner: { margin: 20 },
  mfa: { maxWidth: 480, width: '100%', gap: 12, backgroundColor: '#FFFFFF', borderColor: '#E7DEF3',
    borderWidth: 1, borderRadius: 14, padding: 18 },
});

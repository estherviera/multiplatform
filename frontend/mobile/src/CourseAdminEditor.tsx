import { useEffect, useState } from 'react';
import { ActivityIndicator, Modal, ScrollView, StyleSheet, Text, TextInput, useWindowDimensions, View } from 'react-native';
import type { AdminCompany, AdminCourse, AdminTrainer, CourseEdit, EditableRevision, Page } from './courseAdmin';
import type { CatalogTaxonomy } from './catalog';
import { MAX_OFFSET } from './catalog';
import { AdminButton, messageOf } from './CourseAdminControls';
import { SyllabusEditor } from './SyllabusEditor';
import { AuthorLessonPdfs } from './AuthorLessonPdfs';
import type { LessonMediaApi } from './lessonMedia';
import type { RunVerified } from './session';
import { color, displayFont, ui } from './design';

type Save = CourseEdit | { kind: 'create'; companyId: string; title: string };
type Props = {
  item?: AdminCourse;
  createCompanies: AdminCompany[];
  initialCompanyId?: string;
  getTaxonomy: (signal?: AbortSignal) => Promise<CatalogTaxonomy>;
  getTrainers: (companyId: string, offset: number) => Promise<Page<AdminTrainer> | undefined>;
  getRevision: (item: AdminCourse, number?: number) => Promise<EditableRevision | null | undefined>;
  onSave: (change: Save) => Promise<void>;
  onClose: () => void;
  busy: boolean;
  media?: LessonMediaApi;
  runVerified: RunVerified;
  onMediaBusyChange: (busy: boolean) => void;
};

const labels = { public: 'Público', private: 'Privado', unlisted: 'No listado' } as const;

export function CourseAdminEditor({
  item, createCompanies, initialCompanyId, getTaxonomy, getTrainers, getRevision, onSave, onClose, busy, media, runVerified, onMediaBusyChange,
}: Props) {
  const { width } = useWindowDimensions();
  const wide = width >= 1150;
  const [title, setTitle] = useState(item?.title ?? '');
  const [company, setCompany] = useState(
    createCompanies.find(candidate => candidate.id === initialCompanyId)?.id ?? createCompanies[0]?.id ?? '',
  );
  const [category, setCategory] = useState(item?.categoryId ?? '');
  const [topics, setTopics] = useState(item?.topicIds ?? []);
  const [taxonomy, setTaxonomy] = useState<CatalogTaxonomy>();
  const [taxonomyError, setTaxonomyError] = useState('');
  const [trainerPage, setTrainerPage] = useState<Page<AdminTrainer>>();
  const [trainerOffset, setTrainerOffset] = useState(0);
  const [trainerError, setTrainerError] = useState('');
  const [reload, setReload] = useState(0);
  const [price, setPrice] = useState(String(item?.priceMinor ?? 0));
  const [currency, setCurrency] = useState(item?.currency ?? 'EUR');
  const [visibility, setVisibility] = useState<AdminCourse['visibility']>(item?.visibility ?? 'private');
  const [archiveConfirm, setArchiveConfirm] = useState(false);
  const [syllabus, setSyllabus] = useState(false);
  const [baseRevision, setBaseRevision] = useState<EditableRevision>();
  const [latestRevision, setLatestRevision] = useState<number>();
  const [revisionNumber, setRevisionNumber] = useState('');
  const [loadingRevision, setLoadingRevision] = useState(false);
  const [error, setError] = useState('');

  useEffect(() => {
    if (!item?.actions.classify) return;
    const controller = new AbortController();
    setTaxonomyError('');
    getTaxonomy(controller.signal).then(result => {
      if (!controller.signal.aborted) setTaxonomy(result);
    }).catch(error => {
      if (!controller.signal.aborted) setTaxonomyError(messageOf(error));
    });
    return () => controller.abort();
  }, [getTaxonomy, item, reload]);

  useEffect(() => {
    if (!item?.actions.assignTrainers) return;
    let active = true;
    setTrainerPage(undefined);
    setTrainerError('');
    getTrainers(item.companyId, trainerOffset).then(result => {
      if (active && result) setTrainerPage(result);
    }).catch(error => { if (active) setTrainerError(messageOf(error)); });
    return () => { active = false; };
  }, [getTrainers, item, trainerOffset, reload]);

  async function submit(change: Save) {
    setError('');
    try {
      await onSave(change);
    } catch (failure) {
      setError(messageOf(failure));
    }
  }

  async function prepareRevision(number?: number) {
    if (!item || loadingRevision) return;
    setLoadingRevision(true);
    setError('');
    try {
      const revision = await getRevision(item, number);
      if (revision === null) return;
      if (number === undefined) setLatestRevision(revision?.number);
      setBaseRevision(revision);
      setRevisionNumber(revision ? String(revision.number) : '');
      setSyllabus(true);
    } catch (failure) {
      setError(messageOf(failure));
    } finally {
      setLoadingRevision(false);
    }
  }

  const allowed = item?.actions;
  const hasActions = allowed && Object.values(allowed).some(Boolean);
  const content = <View style={[styles.card, wide && styles.dock]}>
    <View style={styles.header}>
      <View style={styles.headerText}>
        <Text style={styles.title} accessibilityRole="header">{item?.title ?? 'Nuevo curso'}</Text>
        {item && <Text style={styles.muted}>{item.companyName}{item.companyStatus === 'suspended' ? ' · Empresa suspendida' : ''}</Text>}
      </View>
      <AdminButton label="Cerrar" secondary disabled={busy} onPress={onClose} />
    </View>
    {error !== '' && <Text accessibilityLiveRegion="polite" style={styles.error}>{error}</Text>}
    {!item ? <View style={styles.section}>
      <Text style={styles.subtitle}>Empresa</Text>
      <View style={styles.row}>{createCompanies.map(candidate => (
        <AdminButton key={candidate.id} label={candidate.name} selected={company === candidate.id}
          secondary disabled={busy} onPress={() => setCompany(candidate.id)} />
      ))}</View>
      <Field label="Título del curso" value={title} onChangeText={setTitle} editable={!busy} maxLength={160} />
      <AdminButton label="Crear borrador" disabled={busy || !company || !title.trim()} onPress={() => {
        void submit({ kind: 'create', companyId: company, title: title.trim() });
      }} />
    </View> : <>
      {!hasActions && <Text style={styles.muted}>Tu cuenta puede consultar este curso. Las acciones disponibles dependen del estado y de tu rol.</Text>}
      {allowed?.editTitle && <View style={styles.section}>
        <Field label="Título del curso" value={title} onChangeText={setTitle} editable={!busy} maxLength={160} />
        <AdminButton label="Guardar título" secondary disabled={busy || !title.trim() || title.trim() === item.title}
          onPress={() => void submit({ kind: 'rename', title: title.trim() })} />
      </View>}
      {allowed?.classify && <View style={styles.section}>
        <Text style={styles.subtitle}>Clasificación</Text>
        {taxonomyError ? <><Text style={styles.error}>{taxonomyError}</Text>
          <AdminButton label="Reintentar" secondary onPress={() => setReload(value => value + 1)} /></>
          : taxonomy ? <>
            <Text style={styles.muted}>Categoría</Text>
            <View style={styles.row}>
              <AdminButton label="Sin categoría" secondary selected={!category} disabled={busy} onPress={() => setCategory('')} />
              {taxonomy.categories.map(value => (
                <AdminButton key={value.id} label={value.label} secondary selected={category === value.id}
                  disabled={busy} onPress={() => setCategory(value.id)} />
              ))}
            </View>
            <Text style={styles.muted}>Temáticas</Text>
            <View style={styles.row}>{taxonomy.topics.map(value => (
              <AdminButton key={value.id} label={value.label} secondary selected={topics.includes(value.id)}
                disabled={busy} onPress={() => setTopics(values => values.includes(value.id)
                  ? values.filter(id => id !== value.id) : [...values, value.id])} />
            ))}</View>
            <AdminButton label="Guardar clasificación" secondary disabled={busy}
              onPress={() => void submit({ kind: 'classify', categoryId: category || null, topicIds: topics })} />
          </> : <ActivityIndicator color={color.accent} accessibilityLabel="Cargando categorías" />}
      </View>}
      {allowed?.assignTrainers && <View style={styles.section}>
        <Text style={styles.subtitle}>Equipo docente</Text>
        {trainerError ? <><Text style={styles.error}>{trainerError}</Text>
          <AdminButton label="Reintentar" secondary onPress={() => setReload(value => value + 1)} /></>
          : !trainerPage ? <ActivityIndicator color={color.accent} accessibilityLabel="Cargando formadores" />
            : <>
              {trainerPage.items.length === 0 && <Text style={styles.muted}>No hay formadores activos en esta página.</Text>}
              {trainerPage.items.map(trainer => {
                const assigned = item.trainerIds.includes(trainer.id);
                const primary = item.primaryTrainerId === trainer.id;
                return <View style={styles.person} key={trainer.id}>
                  <Text style={styles.label}>{trainer.displayName}</Text>
                  <Text style={styles.muted}>{primary ? 'Formador principal' : assigned ? 'Asignado a este curso' : 'Disponible'}</Text>
                  <View style={styles.row}>
                    {!assigned && <AdminButton label="Asignar" secondary disabled={busy}
                      onPress={() => void submit({ kind: 'assign', trainerId: trainer.id })} />}
                    {assigned && !primary && <AdminButton label="Designar principal" secondary disabled={busy}
                      onPress={() => void submit({ kind: 'primary', trainerId: trainer.id })} />}
                    {assigned && allowed.removeTrainers && <AdminButton label="Retirar" danger secondary disabled={busy}
                      onPress={() => void submit({ kind: 'remove', trainerId: trainer.id })} />}
                  </View>
                </View>;
              })}
              {trainerOffset > 0 && <AdminButton label="Formadores anteriores" secondary disabled={busy}
                onPress={() => setTrainerOffset(value => Math.max(0, value - trainerPage.limit))} />}
              {trainerPage.hasMore && trainerOffset + trainerPage.limit <= MAX_OFFSET && (
                <AdminButton label="Más formadores" secondary disabled={busy} onPress={() => setTrainerOffset(value => value + trainerPage.limit)} />
              )}
            </>}
        {item.primaryTrainerId && !item.primaryTrainerActive && <Text style={styles.muted}>Designa un nuevo principal. El actual ya no está activo.</Text>}
      </View>}
      {(allowed?.publish || allowed?.archive || allowed?.editTitle && !item.primaryTrainerActive || item.status === 'published' && !item.primaryTrainerActive) &&
        <View style={styles.section}>
          <Text style={styles.subtitle}>Publicación</Text>
          {!allowed?.publish && !allowed?.archive && !item.primaryTrainerActive &&
            <Text style={styles.muted}>La empresa debe designar un formador principal activo para continuar.</Text>}
          {allowed?.publish && <>
            <View style={styles.row}>{(Object.keys(labels) as AdminCourse['visibility'][]).map(value => (
              <AdminButton key={value} label={labels[value]} secondary selected={visibility === value}
                disabled={busy} onPress={() => setVisibility(value)} />
            ))}</View>
            <Field label="Precio en unidades menores (0 para gratuito)" value={price} onChangeText={setPrice}
              editable={!busy} keyboardType="number-pad" />
            <Field label="Moneda" value={currency} onChangeText={value => setCurrency(value.toUpperCase())}
              editable={!busy} maxLength={3} />
            <AdminButton label="Publicar curso" disabled={busy || !/^\d+$/.test(price) || !Number.isSafeInteger(Number(price)) || !/^[A-Z]{3}$/.test(currency)}
              onPress={() => void submit({ kind: 'publish', visibility, priceMinor: Number(price), currency })} />
          </>}
          {allowed?.archive && (archiveConfirm ? <View style={styles.section}>
            <Text style={styles.muted}>El curso se retira del catálogo público. Las matrículas existentes conservan acceso de lectura al temario y dejan de registrar progreso.</Text>
            <View style={styles.row}>
              <AdminButton label="Cancelar" secondary disabled={busy} onPress={() => setArchiveConfirm(false)} />
              <AdminButton label="Confirmar archivo" secondary danger disabled={busy} onPress={() => void submit({ kind: 'archive' })} />
            </View>
          </View> : <AdminButton label="Archivar curso" icon="archive-outline" danger secondary disabled={busy}
            onPress={() => setArchiveConfirm(true)} />)}
        </View>}
      {allowed?.publishRevision && <View style={styles.section}>
        <Text style={styles.subtitle}>Temario</Text>
        {loadingRevision && <ActivityIndicator color={color.accent} accessibilityLabel="Cargando temario" />}
        {syllabus ? <>
          {baseRevision && latestRevision && <View style={styles.section}>
            <Text style={styles.muted}>Versión base {baseRevision.number} · Última versión {latestRevision}</Text>
            {latestRevision > 1 && <>
              <Field label="Número de la versión base" value={revisionNumber} onChangeText={setRevisionNumber}
                editable={!busy && !loadingRevision} keyboardType="number-pad" />
              <AdminButton label="Cargar otra versión como base" secondary
                disabled={busy || loadingRevision || !/^\d+$/.test(revisionNumber) || Number(revisionNumber) < 1 ||
                  Number(revisionNumber) > latestRevision || Number(revisionNumber) === baseRevision.number}
                onPress={() => void prepareRevision(Number(revisionNumber))} />
            </>}
          </View>}
          <SyllabusEditor key={baseRevision?.id ?? 'new'} initialRevision={baseRevision} allowIncomplete={item.status === 'draft'} busy={busy || loadingRevision}
            onPublish={value => submit({ kind: 'revision', syllabus: value })} />
        </> : <AdminButton label="Preparar revisión del temario" secondary disabled={busy || loadingRevision}
          onPress={() => void prepareRevision()} />}
      </View>}
      {media && allowed?.publishRevision && <View style={styles.section}>
        <AuthorLessonPdfs item={item} api={media} runVerified={runVerified} busy={busy} onBusyChange={onMediaBusyChange} />
      </View>}
    </>}
    {busy && <ActivityIndicator color={color.accent} accessibilityLabel="Guardando cambios" />}
  </View>;

  if (wide) return content;
  return <Modal visible animationType="none" transparent onRequestClose={() => { if (!busy) onClose(); }}>
    <ScrollView style={styles.overlay} contentContainerStyle={styles.sheet} keyboardShouldPersistTaps="handled">
      {content}
    </ScrollView>
  </Modal>;
}

function Field({ label, ...input }: { label: string } & React.ComponentProps<typeof TextInput>) {
  return <View style={styles.field}>
    <Text style={styles.label}>{label}</Text>
    <TextInput accessibilityLabel={label} {...input} style={styles.input} />
  </View>;
}

const styles = StyleSheet.create({
  card: { backgroundColor: color.paper, borderTopWidth: 4, borderColor: color.gold, padding: 18, gap: 16 },
  dock: { width: '42%', maxWidth: 520 },
  header: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'flex-start', gap: 10 },
  headerText: { flex: 1, minWidth: 0, gap: 4 },
  title: { color: color.ink, fontFamily: displayFont, fontSize: 27 },
  subtitle: { color: color.ink, fontFamily: displayFont, fontSize: 22 },
  label: { color: color.ink, fontWeight: '700', fontSize: 14 },
  muted: { color: color.muted, lineHeight: 21, fontSize: 14 },
  field: { gap: 6 },
  section: { gap: 10, paddingTop: 12, borderTopColor: color.rule, borderTopWidth: 1 },
  row: { flexDirection: 'row', flexWrap: 'wrap', gap: 7 },
  input: ui.input,
  error: { color: color.danger },
  person: { padding: 10, gap: 6, backgroundColor: color.canvas },
  overlay: { backgroundColor: color.scrim },
  sheet: { width: '100%', maxWidth: 640, alignSelf: 'center', padding: 12, paddingTop: 44, paddingBottom: 60 },
});

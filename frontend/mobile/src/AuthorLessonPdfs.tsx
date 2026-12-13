import { useEffect, useRef, useState } from 'react';
import { ActivityIndicator, StyleSheet, Text, View } from 'react-native';
import * as DocumentPicker from 'expo-document-picker';
import { File, Paths } from 'expo-file-system';
import { AdminButton, messageOf } from './CourseAdminControls';
import type { AdminCourse } from './courseAdmin';
import { color } from './design';
import { checkPdfSize, type AuthorRevision, type LessonMediaApi } from './lessonMedia';
import { LessonPdfs } from './LessonPdfs';
import type { RunVerified } from './session';

type Props = {
  item: AdminCourse; api: LessonMediaApi; runVerified: RunVerified;
  busy: boolean; onBusyChange: (busy: boolean) => void;
};

export function AuthorLessonPdfs({ item, api, runVerified, busy, onBusyChange }: Props) {
  const [revision, setRevision] = useState<AuthorRevision>();
  const [lessonId, setLessonId] = useState<string>();
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [updated, setUpdated] = useState(0);
  const [filesReady, setFilesReady] = useState(false);
  const pending = useRef(false);
  const mounted = useRef(false);
  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; };
  }, []);

  async function loadRevision() {
    if (pending.current) return;
    pending.current = true;
    setLoading(true);
    setLessonId(undefined);
    setRevision(undefined);
    setError('');
    setNotice('');
    try {
      const latest = await runVerified((token, signal) => api.latest(item.companyId, item.id, { token, signal }));
      if (latest && mounted.current) setRevision(latest);
    } catch (err) {
      if (mounted.current) setError(messageOf(err));
    } finally {
      pending.current = false;
      if (mounted.current) setLoading(false);
    }
  }

  async function upload() {
    if (!lessonId || !filesReady || pending.current) return;
    pending.current = true;
    onBusyChange(true);
    setError('');
    setNotice('');
    let cachedFile: File | undefined;
    try {
      const picked = await DocumentPicker.getDocumentAsync({
        type: 'application/pdf', multiple: false, copyToCacheDirectory: true, base64: false,
      });
      if (picked.canceled || !mounted.current) return;
      const asset = picked.assets[0];
      const nativeFile = asset.file ? undefined : new File(asset.uri);
      if (nativeFile && nativeFile.uri.startsWith(Paths.cache.uri)) cachedFile = nativeFile;
      const file = asset.file ?? nativeFile;
      if (!file) return;
      checkPdfSize(file.size);
      const bytes = await file.arrayBuffer();
      const result = await runVerified((token, signal) => api.upload(lessonId, bytes, { token, signal }));
      if (result && mounted.current) {
        setNotice(`PDF adjuntado a la revisión ${revision?.number}.`);
        setUpdated(value => value + 1);
      }
    } catch (err) {
      if (mounted.current) setError(messageOf(err));
    } finally {
      try { cachedFile?.delete(); } catch { /* The system can clean its cache later. */ }
      pending.current = false;
      onBusyChange(false);
    }
  }

  return <View style={styles.group}>
    <Text accessibilityRole="header" style={styles.title}>PDF de las lecciones</Text>
    <Text style={styles.muted}>
      Adjunta archivos de hasta 5 MiB a la revisión actual. Quienes ya abrieron una revisión anterior siguen viendo los archivos de esa revisión.
    </Text>
    <AdminButton label={revision ? 'Actualizar revisión' : 'Cargar lecciones de la revisión'} secondary
      disabled={busy || loading} onPress={() => void loadRevision()} />
    {loading && <ActivityIndicator color={color.accent} accessibilityLabel="Cargando lecciones de la revisión" />}
    {revision && <View style={styles.group}>
      <Text style={styles.muted}>Revisión {revision.number} · Selecciona la lección</Text>
      {revision.modules.map(module => <View key={module.id} style={styles.group}>
        <Text style={styles.label}>{module.title}</Text>
        {module.lessons.map(lesson => <AdminButton key={lesson.id} label={lesson.title} selected={lessonId === lesson.id}
          secondary disabled={busy} onPress={() => {
            if (lessonId !== lesson.id) setFilesReady(false);
            setLessonId(lesson.id); setError(''); setNotice('');
          }} />)}
      </View>)}
      {lessonId && <>
        <LessonPdfs key={lessonId} api={api} runVerified={runVerified} lessonId={lessonId} updated={updated}
          onReadyChange={setFilesReady} />
        <AdminButton label={busy ? 'Procesando PDF…' : 'Seleccionar y subir PDF'} disabled={busy || !filesReady}
          onPress={() => void upload()} />
      </>}
    </View>}
    {notice !== '' && <Text style={styles.label} accessibilityLiveRegion="polite">{notice}</Text>}
    {error !== '' && <Text style={styles.error} accessibilityLiveRegion="polite">{error}</Text>}
  </View>;
}

const styles = StyleSheet.create({
  group: { gap: 8 },
  title: { color: color.ink, fontSize: 20, fontWeight: '700' },
  label: { color: color.ink, fontWeight: '700' },
  muted: { color: color.muted, lineHeight: 20 },
  error: { color: color.danger },
});

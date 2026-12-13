import { useEffect, useRef, useState } from 'react';
import { ActivityIndicator, Linking, Platform, StyleSheet, Text, View } from 'react-native';
import { AdminButton, messageOf } from './CourseAdminControls';
import { color } from './design';
import type { LessonMediaApi, Attachment } from './lessonMedia';
import type { RunVerified } from './session';

type Props = {
  api: LessonMediaApi; runVerified: RunVerified; lessonId: string; updated?: number;
  onReadyChange?: (ready: boolean) => void;
};

export function LessonPdfs({ api, runVerified, lessonId, updated, onReadyChange }: Props) {
  const [list, setList] = useState<Attachment[]>();
  const [reload, setReload] = useState(0);
  const [listError, setListError] = useState('');
  const [downloadError, setDownloadError] = useState('');
  const [opening, setOpening] = useState<string>();
  const [link, setLink] = useState<{ id: string; url: string; expiresAt: number }>();
  const pending = useRef(false);
  const mounted = useRef(false);

  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; };
  }, []);

  useEffect(() => {
    let active = true;
    onReadyChange?.(false);
    setListError('');
    setList(undefined);
    setLink(undefined);
    runVerified((token, signal) => api.list(lessonId, { token, signal })).then(result => {
      if (active && result) {
        setList(result);
        onReadyChange?.(true);
      }
    }).catch(error => { if (active) setListError(messageOf(error)); });
    return () => { active = false; };
  }, [api, runVerified, lessonId, reload, updated, onReadyChange]);

  async function open(id: string) {
    if (pending.current) return;
    pending.current = true;
    setDownloadError('');
    setOpening(id);
    try {
      if (Platform.OS === 'web' && link?.id === id && Date.now() < link.expiresAt) {
        await Linking.openURL(link.url);
        setLink(undefined);
        return;
      }
      setLink(undefined);
      const result = await runVerified((token, signal) => api.download(id, { token, signal }));
      if (!result || !mounted.current) return;
      if (Platform.OS === 'web') {
        setLink({ id, url: result.url, expiresAt: Date.now() + Math.max(0, result.expiresIn - 5) * 1000 });
      } else {
        await Linking.openURL(result.url);
      }
    } catch (error) {
      if (mounted.current) setDownloadError(messageOf(error));
    } finally {
      pending.current = false;
      if (mounted.current) setOpening(undefined);
    }
  }

  return <View style={styles.group}>
    <Text style={styles.label}>Materiales PDF</Text>
    {!list && !listError && <ActivityIndicator color={color.accent} accessibilityLabel="Cargando archivos PDF" />}
    {listError !== '' && <Text style={styles.error} accessibilityLiveRegion="polite">{listError}</Text>}
    {list?.length === 0 && <Text style={styles.muted}>Esta lección todavía no tiene PDF.</Text>}
    {list?.map((item, index) => {
      const label = `PDF ${index + 1} · ${Math.ceil(item.size / 1024)} KiB`;
      return <AdminButton key={item.id} secondary
        label={opening === item.id ? 'Preparando PDF…'
          : Platform.OS === 'web' && link?.id !== item.id ? `Preparar ${label}` : `Abrir ${label}`}
        disabled={opening !== undefined} onPress={() => void open(item.id)} />;
    })}
    {downloadError !== '' && <Text style={styles.error} accessibilityLiveRegion="polite">{downloadError}</Text>}
    {(list !== undefined || listError !== '') && <AdminButton label="Actualizar archivos" secondary disabled={opening !== undefined}
      onPress={() => { setDownloadError(''); setReload(value => value + 1); }} />}
  </View>;
}

const styles = StyleSheet.create({
  group: { gap: 8, paddingVertical: 8 },
  label: { fontWeight: '700', color: color.ink },
  muted: { color: color.muted },
  error: { color: color.danger },
});

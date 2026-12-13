import { useRef, useState } from 'react';
import { StyleSheet, Text, TextInput, View } from 'react-native';
import { AdminButton } from './CourseAdminControls';
import type { EditableRevision } from './courseAdmin';
import { color, ui } from './design';

type Question = { id: number; prompt: string; options: string[]; answer: string };
type LessonDraft = {
  id: number; title: string; activityKey: string; prerequisiteKey: string; kind: 'text' | 'exercise';
  body: string; resourceUrl: string; maxAttempts: string; passingScore: string; questions: Question[];
};
type ModuleDraft = { id: number; title: string; lessons: LessonDraft[] };

const lesson = (id: number): LessonDraft => ({
  id, title: '', activityKey: '', prerequisiteKey: '', kind: 'text', body: '', resourceUrl: '',
  maxAttempts: '3', passingScore: '70', questions: [],
});

function draftFromRevision(revision?: EditableRevision) {
  let lastId = 0;
  const modules: ModuleDraft[] = revision ? revision.modules.map(module => ({
    id: ++lastId, title: module.title,
    lessons: module.lessons.map(item => ({
      ...lesson(++lastId),
      title: item.title, activityKey: item.activityKey, kind: item.kind, body: item.body,
      resourceUrl: item.resourceUrl ?? '', prerequisiteKey: item.prerequisiteKey ?? '',
      ...(item.exercise && {
        maxAttempts: String(item.exercise.maxAttempts), passingScore: String(item.exercise.passingScorePercent),
        questions: item.exercise.questions.map(question => ({
          id: ++lastId, prompt: question.prompt, options: [...question.options], answer: String(question.correctOption + 1),
        })),
      }),
    })),
  })) : [{ id: ++lastId, title: '', lessons: [lesson(++lastId)] }];
  return { modules, lastId };
}

export function SyllabusEditor({ initialRevision, allowIncomplete, busy, onPublish }: {
  initialRevision?: EditableRevision; allowIncomplete: boolean; busy: boolean; onPublish: (syllabus: unknown) => Promise<void>;
}) {
  const [initial] = useState(() => draftFromRevision(initialRevision));
  const counter = useRef(initial.lastId);
  const [modules, setModules] = useState(initial.modules);
  const [openLesson, setOpenLesson] = useState<number | undefined>(initialRevision ? undefined : initial.modules[0]?.lessons[0]?.id);
  const [confirm, setConfirm] = useState(false);
  const [error, setError] = useState('');
  function editModule(id: number, patch: Partial<ModuleDraft>) {
    setModules(current => current.map(value => value.id === id ? { ...value, ...patch } : value));
  }
  function editLesson(moduleId: number, id: number, patch: Partial<LessonDraft>) {
    setModules(current => current.map(module => module.id === moduleId ? {
      ...module, lessons: module.lessons.map(value => value.id === id ? { ...value, ...patch } : value),
    } : module));
  }
  function editQuestion(moduleId: number, item: LessonDraft, id: number, patch: Partial<Question>) {
    editLesson(moduleId, item.id, { questions: item.questions.map(value => value.id === id ? { ...value, ...patch } : value) });
  }
  function payload() {
    const previous = new Set<string>();
    return { modules: modules.map(module => {
      if (!module.title.trim() || !module.lessons.length) throw new Error('Cada módulo necesita un título y al menos una lección.');
      return { title: module.title.trim(), lessons: module.lessons.map(item => {
        const activityKey = item.activityKey.trim();
        const prerequisiteKey = item.prerequisiteKey.trim() || undefined;
        const resourceUrl = item.resourceUrl.trim() || undefined;
        if (!item.title.trim() || !/^[a-z0-9][a-z0-9-]{0,63}$/.test(activityKey) || previous.has(activityKey)) {
          throw new Error('Cada lección necesita un título y una clave única en minúsculas, con números o guiones.');
        }
        if (prerequisiteKey && !previous.has(prerequisiteKey)) throw new Error('El prerrequisito debe aparecer antes en el temario.');
        if (resourceUrl && !resourceUrl.startsWith('https://')) throw new Error('Los enlaces de las lecciones requieren HTTPS.');
        previous.add(activityKey);
        const common = { title: item.title.trim(), activityKey, prerequisiteKey, resourceUrl, kind: item.kind, body: item.body };
        if (item.kind === 'text') {
          if (!allowIncomplete && !item.body.trim() && !resourceUrl) throw new Error('Cada lección de texto necesita contenido o un enlace.');
          return common;
        }
        const maxAttempts = Number(item.maxAttempts);
        const passingScorePercent = Number(item.passingScore);
        if (!/^\d+$/.test(item.maxAttempts) || maxAttempts < 1 || maxAttempts > 20 ||
            !/^\d+$/.test(item.passingScore) || passingScorePercent < 0 || passingScorePercent > 100 ||
            !item.questions.length) throw new Error('Configura los intentos, el porcentaje de aprobado y al menos una pregunta.');
        const questions = item.questions.map(question => {
          const options = question.options.map(option => option.trim());
          const correctOption = Number(question.answer) - 1;
          if (!question.prompt.trim() || options.length < 2 || options.length > 8 ||
              options.some(option => !option || option.length > 300) ||
              !/^\d+$/.test(question.answer) || correctOption < 0 || correctOption >= options.length) {
            throw new Error('Cada pregunta necesita entre dos y ocho opciones y el número de la opción correcta.');
          }
          return { prompt: question.prompt.trim(), options, correctOption };
        });
        return { ...common, exercise: { maxAttempts, passingScorePercent, questions } };
      }) };
    }) };
  }

  return <View style={styles.stack}>
    <Text style={styles.hint}>Envía el temario completo. Los alumnos con una revisión fijada conservan su versión.</Text>
    {modules.map((module, index) => <View key={module.id} style={styles.module}>
      <Field label={'Título del módulo ' + (index + 1)} value={module.title}
        onChangeText={value => editModule(module.id, { title: value })} maxLength={200} editable={!busy} />
      {module.lessons.map((item, index) => <View key={item.id} style={styles.group}>
        <AdminButton label={item.title || 'Lección ' + (index + 1)} secondary selected={openLesson === item.id}
          disabled={busy} onPress={() => setOpenLesson(current => current === item.id ? undefined : item.id)} />
        {openLesson === item.id && <>
        <Field label={'Título de la lección ' + (index + 1)} value={item.title}
          onChangeText={title => editLesson(module.id, item.id, { title })} maxLength={200} editable={!busy} />
        <Field label="Clave de actividad" value={item.activityKey} placeholder="por-ejemplo-introduccion"
          onChangeText={activityKey => editLesson(module.id, item.id, { activityKey })} maxLength={64} editable={!busy} />
        <Field label="Prerrequisito (opcional)" value={item.prerequisiteKey}
          onChangeText={prerequisiteKey => editLesson(module.id, item.id, { prerequisiteKey })} maxLength={64} editable={!busy} />
        <Field label="Enlace HTTPS (opcional)" value={item.resourceUrl}
          onChangeText={resourceUrl => editLesson(module.id, item.id, { resourceUrl })} maxLength={2048} editable={!busy} />
        <View style={styles.row}>
          <AdminButton label="Texto" secondary selected={item.kind === 'text'} disabled={busy}
            onPress={() => editLesson(module.id, item.id, { kind: 'text' })} />
          <AdminButton label="Ejercicio" secondary selected={item.kind === 'exercise'} disabled={busy}
            onPress={() => editLesson(module.id, item.id, { kind: 'exercise' })} />
        </View>
        <Field label="Contenido de la lección" value={item.body} onChangeText={body => editLesson(module.id, item.id, { body })}
          multiline maxLength={50000} editable={!busy} />
        {item.kind === 'exercise' && <>
            <Field label="Número máximo de intentos" value={item.maxAttempts} onChangeText={maxAttempts => editLesson(module.id, item.id, { maxAttempts })}
              keyboardType="number-pad" maxLength={2} editable={!busy} />
            <Field label="Porcentaje de aprobado" value={item.passingScore} onChangeText={passingScore => editLesson(module.id, item.id, { passingScore })}
              keyboardType="number-pad" maxLength={3} editable={!busy} />
            {item.questions.map(question => <View key={question.id} style={styles.group}>
              <Field label="Enunciado" value={question.prompt} onChangeText={prompt => editQuestion(module.id, item, question.id, { prompt })}
                maxLength={1000} editable={!busy} />
              {question.options.map((option, position) => <Field key={position} label={'Opción ' + (position + 1)}
                value={option} onChangeText={text => editQuestion(module.id, item, question.id, {
                  options: question.options.map((value, index) => index === position ? text : value),
                })} multiline maxLength={300} editable={!busy} />)}
              <View style={styles.row}>
                <AdminButton label="Añadir opción" secondary disabled={busy || question.options.length >= 8}
                  onPress={() => editQuestion(module.id, item, question.id, { options: [...question.options, ''] })} />
                <AdminButton label="Quitar última opción" secondary disabled={busy || question.options.length <= 2}
                  onPress={() => editQuestion(module.id, item, question.id, { options: question.options.slice(0, -1) })} />
              </View>
              <Field label="Número de la opción correcta" value={question.answer}
                onChangeText={answer => editQuestion(module.id, item, question.id, { answer })} keyboardType="number-pad" maxLength={1} editable={!busy} />
              <AdminButton label="Quitar pregunta" secondary danger disabled={busy} onPress={() =>
                editLesson(module.id, item.id, { questions: item.questions.filter(value => value.id !== question.id) })} />
            </View>)}
            <AdminButton label="Añadir pregunta" secondary disabled={busy || item.questions.length >= 50} onPress={() =>
              editLesson(module.id, item.id, { questions: [...item.questions, { id: ++counter.current, prompt: '', options: ['', ''], answer: '1' }] })} />
          </>}
        {module.lessons.length > 1 && <AdminButton label="Quitar lección" secondary danger disabled={busy}
          onPress={() => editModule(module.id, { lessons: module.lessons.filter(value => value.id !== item.id) })} />}
        </>}
      </View>)}
      <View style={styles.row}>
        <AdminButton label="Añadir lección" secondary disabled={busy || modules.reduce((count, value) => count + value.lessons.length, 0) >= 500}
          onPress={() => {
            const added = lesson(++counter.current);
            editModule(module.id, { lessons: [...module.lessons, added] });
            setOpenLesson(added.id);
          }} />
        {modules.length > 1 && <AdminButton label="Quitar módulo" secondary danger disabled={busy}
          onPress={() => setModules(values => values.filter(value => value.id !== module.id))} />}
      </View>
    </View>)}
    <AdminButton label="Añadir módulo" secondary disabled={busy || modules.length >= 50 || modules.reduce((count, value) => count + value.lessons.length, 0) >= 500}
      onPress={() => {
        const newModule = { id: ++counter.current, title: '', lessons: [lesson(++counter.current)] };
        setModules(values => [...values, newModule]);
        setOpenLesson(newModule.lessons[0].id);
      }} />
    {error !== '' && <Text style={styles.error} accessibilityLiveRegion="polite">{error}</Text>}
    {confirm ? <View style={styles.stack}>
      <Text style={styles.hint}>Esta revisión se usará para los alumnos que aún no tengan una revisión fijada.</Text>
      <View style={styles.row}>
        <AdminButton label="Volver a editar" secondary disabled={busy} onPress={() => setConfirm(false)} />
        <AdminButton label="Confirmar publicación" disabled={busy} onPress={() => {
          try { void onPublish(payload()); } catch (failure) { setError((failure as Error).message); }
        }} />
      </View>
    </View> : <AdminButton label="Revisar publicación" disabled={busy} onPress={() => {
      try { payload(); setError(''); setConfirm(true); } catch (failure) { setError((failure as Error).message); }
    }} />}
  </View>;
}

function Field({ label, ...input }: { label: string } & React.ComponentProps<typeof TextInput>) {
  return <View style={styles.field}>
    <Text style={styles.label}>{label}</Text>
    <TextInput accessibilityLabel={label} {...input} style={[styles.input, input.multiline && styles.multiline]} />
  </View>;
}

const styles = StyleSheet.create({
  stack: { gap: 12 },
  field: { gap: 5 },
  module: { backgroundColor: color.canvas, borderLeftWidth: 3, borderColor: color.accent, padding: 10, gap: 10 },
  group: { borderTopWidth: 1, borderColor: color.rule, paddingTop: 10, gap: 10 },
  row: { flexDirection: 'row', flexWrap: 'wrap', gap: 7 },
  hint: { color: color.muted, lineHeight: 20, fontSize: 14 },
  label: { color: color.ink, fontWeight: '700', fontSize: 14 },
  input: ui.input,
  multiline: { minHeight: 96, textAlignVertical: 'top' },
  error: { color: color.danger },
});

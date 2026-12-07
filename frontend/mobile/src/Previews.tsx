// Vistas previas de Comunidad, Mensajes y Calendario para probar el diseño.
// Todo es de ejemplo y vive en memoria: todavía no hablan con ningún servidor.
// App.tsx solo las activa en desarrollo.
import { useState } from 'react';
import { Pressable, ScrollView, StyleSheet, Text, TextInput, View } from 'react-native';

export type PreviewView = 'community' | 'messages' | 'calendar';

// Cada curso tiene su propia comunidad: no hay publicaciones generales.
const communities = ['Java desde cero', 'Color y tipografía', 'Inglés para el trabajo'];

const initialPosts = [
  { id: 1, author: 'Lucía', course: 'Java desde cero', text: '¿Alguien me explica la diferencia entre int e Integer?', likes: 3, liked: false },
  { id: 2, author: 'Marcos', course: 'Color y tipografía', text: 'Comparto la paleta que he hecho para la práctica. ¿Qué os parece?', likes: 7, liked: false },
  { id: 3, author: 'Nadia', course: 'Inglés para el trabajo', text: '¿Quién se apunta a practicar entrevistas esta semana?', likes: 2, liked: false },
];

const chatGroups = ['Profesores', 'Compañeros'] as const;

const initialChats = [
  { group: 'Profesores', name: 'Profe de Java', course: 'Java desde cero', messages: [{ mine: false, text: '¡Hola! Pregúntame lo que necesites del curso.' }] },
  { group: 'Profesores', name: 'Tutora de Inglés', course: 'Inglés para el trabajo', messages: [{ mine: false, text: 'Recuerda practicar la lección 2 antes del jueves.' }] },
  { group: 'Compañeros', name: 'Lucía', course: 'Java desde cero', messages: [{ mine: false, text: '¿Hacemos juntas el ejercicio de Java?' }] },
  { group: 'Compañeros', name: 'Marcos', course: 'Color y tipografía', messages: [{ mine: false, text: 'Te paso mi paleta cuando la termine.' }] },
  { group: 'Compañeros', name: 'Nadia', course: 'Inglés para el trabajo', messages: [{ mine: false, text: '¿Practicamos una entrevista el viernes?' }] },
];

// Un color por curso: `solid` para el punto y el día elegido, `soft` para marcar el día.
const courseColors: Record<string, { solid: string; soft: string }> = {
  'Java desde cero': { solid: '#7438E8', soft: '#E7DBFF' },
  'Color y tipografía': { solid: '#C92A70', soft: '#FFDCEB' },
  'Inglés para el trabajo': { solid: '#B85C00', soft: '#FFE6C7' },
};

const events = [
  { day: 9, title: 'Tutoría de Java', time: '17:00', course: 'Java desde cero' },
  { day: 11, title: 'Entrega: paleta de colores', time: '23:59', course: 'Color y tipografía' },
  { day: 17, title: 'Clase en directo de Inglés', time: '18:30', course: 'Inglés para el trabajo' },
];

export function PreviewScreen({ view }: { view: PreviewView }) {
  const [posts, setPosts] = useState(initialPosts);
  const [course, setCourse] = useState(communities[0]);
  const [drafts, setDrafts] = useState<Record<string, string>>({});
  const post = drafts[course] ?? '';
  const setPost = (text: string) => setDrafts({ ...drafts, [course]: text });
  const coursePosts = posts.filter(item => item.course === course);
  const [chats, setChats] = useState(initialChats);
  const [chat, setChat] = useState(0);
  const [message, setMessage] = useState('');
  const [day, setDay] = useState<number>();

  const publish = () => {
    if (!post.trim()) return;
    setPosts([{ id: posts.length + 1, author: 'Tú', course, text: post.trim(), likes: 0, liked: false }, ...posts]);
    setPost('');
  };
  const send = () => {
    if (!message.trim()) return;
    setChats(chats.map((item, index) => index === chat
      ? { ...item, messages: [...item.messages, { mine: true, text: message.trim() }] } : item));
    setMessage('');
  };
  const like = (id: number) => setPosts(posts.map(item => item.id === id
    ? { ...item, liked: !item.liked, likes: item.likes + (item.liked ? -1 : 1) } : item));

  return (
    <ScrollView contentContainerStyle={styles.layout}>
      <Text style={styles.title} accessibilityRole="header">
        {view === 'community' ? 'Comunidad' : view === 'messages' ? 'Mensajes' : 'Calendario'}
      </Text>

      {view === 'community' && <>
        <View style={styles.row}>
          {communities.map(name => (
            <Pressable key={name} accessibilityRole="button" accessibilityState={{ selected: name === course }}
              onPress={() => setCourse(name)} style={[styles.chip, name === course && styles.chipSelected]}>
              <Text style={name === course ? styles.chipTextSelected : styles.body}>{name}</Text>
            </Pressable>
          ))}
        </View>
        <View style={styles.panel}>
          <Text style={styles.heading}>Comunidad de {course}</Text>
          <TextInput style={styles.input} value={post} onChangeText={setPost} onSubmitEditing={publish}
            accessibilityLabel="Escribe una publicación" placeholder={`Escribe a tus compañeros de ${course}…`} />
          <Button label="Publicar" onPress={publish} />
        </View>
        {coursePosts.length === 0 && <Text style={styles.body}>Todavía no hay publicaciones en este curso.</Text>}
        {coursePosts.map(item => (
          <View key={item.id} style={styles.panel}>
            <Text style={styles.tag}>{item.author}</Text>
            <Text style={styles.body}>{item.text}</Text>
            <Pressable accessibilityRole="button" accessibilityState={{ selected: item.liked }} onPress={() => like(item.id)}>
              <Text style={styles.tag}>{item.liked ? '♥' : '♡'} {item.likes} me gusta</Text>
            </Pressable>
          </View>
        ))}
      </>}

      {view === 'messages' && <>
        {chatGroups.map(group => (
          <View key={group} style={styles.group}>
            <Text style={styles.heading}>{group}</Text>
            <View style={styles.row}>
              {chats.map((item, index) => item.group === group && (
                <Pressable key={item.name} accessibilityRole="button" accessibilityState={{ selected: index === chat }}
                  onPress={() => { setChat(index); setMessage(''); }} style={[styles.chip, index === chat && styles.chipSelected]}>
                  <Text style={index === chat ? styles.chipTextSelected : styles.body}>{item.name}</Text>
                </Pressable>
              ))}
            </View>
          </View>
        ))}
        <View style={styles.panel}>
          <Text style={styles.tag}>{chats[chat].name} · {chats[chat].course}</Text>
          {chats[chat].messages.map((item, index) => (
            <View key={index} style={[styles.bubble, item.mine && styles.bubbleMine]}>
              <Text style={item.mine ? styles.chipTextSelected : styles.body}>{item.text}</Text>
            </View>
          ))}
          <TextInput style={styles.input} value={message} onChangeText={setMessage} onSubmitEditing={send}
            accessibilityLabel="Escribe un mensaje" placeholder="Escribe un mensaje…" />
          <Button label="Enviar" onPress={send} />
        </View>
      </>}

      {view === 'calendar' && <>
        <View style={styles.panel}>
          <Text style={styles.heading}>Diciembre 2026</Text>
          <View style={styles.month}>
            {['L', 'M', 'X', 'J', 'V', 'S', 'D'].map(name => <Text key={name} style={[styles.day, styles.tag]}>{name}</Text>)}
            {/* 1 de diciembre de 2026 es martes: un hueco antes. */}
            <View style={styles.day} />
            {Array.from({ length: 31 }, (_, index) => index + 1).map(number => {
              const event = events.find(item => item.day === number);
              const color = event && courseColors[event.course];
              return (
                <Pressable key={number} accessibilityRole="button" accessibilityLabel={event ? `${number} de diciembre, ${event.title}` : `${number} de diciembre`}
                  accessibilityState={{ selected: day === number }} onPress={() => setDay(day === number ? undefined : number)}
                  style={[styles.day, color && { backgroundColor: color.soft },
                    day === number && { backgroundColor: color?.solid ?? '#17112F' }]}>
                  <Text style={day === number ? styles.chipTextSelected : styles.body}>{number}</Text>
                </Pressable>
              );
            })}
          </View>
          <View style={styles.row}>
            {Object.entries(courseColors).map(([name, color]) => (
              <View key={name} style={styles.legend}>
                <View style={[styles.dot, { backgroundColor: color.solid }]} />
                <Text style={styles.body}>{name}</Text>
              </View>
            ))}
          </View>
        </View>
        <View style={styles.panel}>
          <Text style={styles.heading}>{day ? `Día ${day}` : 'Este mes'}</Text>
          {events.filter(event => !day || event.day === day).map(event => (
            <View key={event.title} style={styles.legend}>
              <View style={[styles.dot, { backgroundColor: courseColors[event.course].solid }]} />
              <Text style={styles.body}>{event.day} dic · {event.time} · {event.title}</Text>
            </View>
          ))}
          {day && !events.some(event => event.day === day) && <Text style={styles.body}>No tienes nada este día.</Text>}
        </View>
      </>}
    </ScrollView>
  );
}

function Button({ label, onPress }: { label: string; onPress: () => void }) {
  return (
    <Pressable accessibilityRole="button" onPress={onPress} style={styles.button}>
      <Text style={styles.chipTextSelected}>{label}</Text>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  layout: { width: '100%', maxWidth: 760, alignSelf: 'center', padding: 24, gap: 16 },
  title: { color: '#17112F', fontSize: 28, fontWeight: '800' },
  panel: { padding: 18, gap: 12, borderRadius: 18, borderWidth: 1, borderColor: '#E4E0EF', backgroundColor: '#FFFFFF' },
  heading: { color: '#17112F', fontSize: 18, fontWeight: '800' },
  tag: { color: '#7438E8', fontSize: 13, fontWeight: '700' },
  body: { color: '#17112F', fontSize: 15 },
  input: { minHeight: 48, borderWidth: 1, borderColor: '#E4E0EF', borderRadius: 12, paddingHorizontal: 12, fontSize: 15 },
  button: { alignSelf: 'flex-start', minHeight: 44, justifyContent: 'center', paddingHorizontal: 18, borderRadius: 12, backgroundColor: '#7438E8' },
  group: { gap: 8 },
  row: { flexDirection: 'row', flexWrap: 'wrap', gap: 8 },
  chip: { paddingHorizontal: 16, paddingVertical: 10, borderRadius: 22, borderWidth: 1, borderColor: '#E4E0EF', backgroundColor: '#FFFFFF' },
  chipSelected: { backgroundColor: '#7438E8' },
  chipTextSelected: { color: '#FFFFFF', fontSize: 15, fontWeight: '700' },
  bubble: { alignSelf: 'flex-start', maxWidth: '85%', padding: 12, borderRadius: 14, backgroundColor: '#F1EFF8' },
  bubbleMine: { alignSelf: 'flex-end', backgroundColor: '#7438E8' },
  month: { flexDirection: 'row', flexWrap: 'wrap' },
  day: { width: '14.28%', minHeight: 44, alignItems: 'center', justifyContent: 'center', textAlign: 'center', borderRadius: 10 },
  legend: { flexDirection: 'row', alignItems: 'center', gap: 8, marginRight: 8 },
  dot: { width: 12, height: 12, borderRadius: 6 },
});

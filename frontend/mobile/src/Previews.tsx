// Vistas previas de Comunidad, Mensajes y Calendario para probar el diseño.
// Todo es de ejemplo y vive en memoria: todavía no hablan con ningún servidor.
// App.tsx solo las activa en desarrollo.
import { useState } from 'react';
import { Pressable, ScrollView, StyleSheet, Text, TextInput, View } from 'react-native';

export type PreviewView = 'community' | 'messages' | 'calendar';

const initialPosts = [
  { id: 1, author: 'Lucía', course: 'Java desde cero', text: '¿Alguien me explica la diferencia entre int e Integer?', likes: 3, liked: false },
  { id: 2, author: 'Marcos', course: 'Color y tipografía', text: 'Comparto la paleta que he hecho para la práctica. ¿Qué os parece?', likes: 7, liked: false },
];

const initialChats = [
  { name: 'Profe de Java', messages: [{ mine: false, text: '¡Hola! Pregúntame lo que necesites del curso.' }] },
  { name: 'Tutora de Inglés', messages: [{ mine: false, text: 'Recuerda practicar la lección 2 antes del jueves.' }] },
];

const events = [
  { day: 9, title: 'Tutoría de Java', time: '17:00' },
  { day: 11, title: 'Entrega: paleta de colores', time: '23:59' },
  { day: 17, title: 'Clase en directo de Inglés', time: '18:30' },
];

export function PreviewScreen({ view }: { view: PreviewView }) {
  const [posts, setPosts] = useState(initialPosts);
  const [post, setPost] = useState('');
  const [chats, setChats] = useState(initialChats);
  const [chat, setChat] = useState(0);
  const [message, setMessage] = useState('');
  const [day, setDay] = useState<number>();

  const publish = () => {
    if (!post.trim()) return;
    setPosts([{ id: posts.length + 1, author: 'Tú', course: 'General', text: post.trim(), likes: 0, liked: false }, ...posts]);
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
      <Text style={styles.notice}>Vista previa con datos de ejemplo. Lo que escribas no se guarda.</Text>

      {view === 'community' && <>
        <View style={styles.panel}>
          <TextInput style={styles.input} value={post} onChangeText={setPost} onSubmitEditing={publish}
            accessibilityLabel="Escribe una publicación" placeholder="Escribe una duda o comparte algo…" />
          <Button label="Publicar" onPress={publish} />
        </View>
        {posts.map(item => (
          <View key={item.id} style={styles.panel}>
            <Text style={styles.tag}>{item.author} · {item.course}</Text>
            <Text style={styles.body}>{item.text}</Text>
            <Pressable accessibilityRole="button" accessibilityState={{ selected: item.liked }} onPress={() => like(item.id)}>
              <Text style={styles.tag}>{item.liked ? '♥' : '♡'} {item.likes} me gusta</Text>
            </Pressable>
          </View>
        ))}
      </>}

      {view === 'messages' && <>
        <View style={styles.row}>
          {chats.map((item, index) => (
            <Pressable key={item.name} accessibilityRole="button" accessibilityState={{ selected: index === chat }}
              onPress={() => setChat(index)} style={[styles.chip, index === chat && styles.chipSelected]}>
              <Text style={index === chat ? styles.chipTextSelected : styles.body}>{item.name}</Text>
            </Pressable>
          ))}
        </View>
        <View style={styles.panel}>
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
              const hasEvent = events.some(event => event.day === number);
              return (
                <Pressable key={number} accessibilityRole="button" accessibilityLabel={`${number} de diciembre`}
                  accessibilityState={{ selected: day === number }} onPress={() => setDay(day === number ? undefined : number)}
                  style={[styles.day, hasEvent && styles.dayEvent, day === number && styles.chipSelected]}>
                  <Text style={day === number ? styles.chipTextSelected : styles.body}>{number}</Text>
                </Pressable>
              );
            })}
          </View>
        </View>
        <View style={styles.panel}>
          <Text style={styles.heading}>{day ? `Día ${day}` : 'Este mes'}</Text>
          {events.filter(event => !day || event.day === day).map(event => (
            <Text key={event.title} style={styles.body}>{event.day} dic · {event.time} · {event.title}</Text>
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
  notice: { padding: 12, borderRadius: 12, backgroundColor: '#EFE8FF', color: '#17112F' },
  panel: { padding: 18, gap: 12, borderRadius: 18, borderWidth: 1, borderColor: '#E4E0EF', backgroundColor: '#FFFFFF' },
  heading: { color: '#17112F', fontSize: 18, fontWeight: '800' },
  tag: { color: '#7438E8', fontSize: 13, fontWeight: '700' },
  body: { color: '#17112F', fontSize: 15 },
  input: { minHeight: 48, borderWidth: 1, borderColor: '#E4E0EF', borderRadius: 12, paddingHorizontal: 12, fontSize: 15 },
  button: { alignSelf: 'flex-start', minHeight: 44, justifyContent: 'center', paddingHorizontal: 18, borderRadius: 12, backgroundColor: '#7438E8' },
  row: { flexDirection: 'row', flexWrap: 'wrap', gap: 8 },
  chip: { paddingHorizontal: 16, paddingVertical: 10, borderRadius: 22, borderWidth: 1, borderColor: '#E4E0EF', backgroundColor: '#FFFFFF' },
  chipSelected: { backgroundColor: '#7438E8' },
  chipTextSelected: { color: '#FFFFFF', fontSize: 15, fontWeight: '700' },
  bubble: { alignSelf: 'flex-start', maxWidth: '85%', padding: 12, borderRadius: 14, backgroundColor: '#F1EFF8' },
  bubbleMine: { alignSelf: 'flex-end', backgroundColor: '#7438E8' },
  month: { flexDirection: 'row', flexWrap: 'wrap' },
  day: { width: '14.28%', minHeight: 44, alignItems: 'center', justifyContent: 'center', textAlign: 'center', borderRadius: 10 },
  dayEvent: { backgroundColor: '#EFE8FF' },
});

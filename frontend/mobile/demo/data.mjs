// Cursos inventados del modo demo. Cambia aquí títulos, precios y lecciones para probar cosas.
export const categories = [
  { id: 'demo-programming', label: 'Programación' },
  { id: 'demo-design', label: 'Diseño' },
  { id: 'demo-business', label: 'Negocio' },
  { id: 'demo-languages', label: 'Idiomas' },
];

const course = (id, title, companyName, category, priceMinor) => ({
  id, companyId: `demo-${companyName}`, companyName, title, categoryId: `demo-${category}`,
  topicIds: [], priceMinor, currency: 'EUR',
});

export const courses = [
  course('f0000000-0000-4000-8000-000000000030', 'Java desde cero', 'Academia de ejemplo', 'programming', 0),
  course('f0000000-0000-4000-8000-000000000010', 'Crea tu primera app con Kotlin', 'Código Abierto', 'programming', 2900),
  course('d0000000-0000-4000-8000-000000000001', 'Color y tipografía para pantallas', 'Estudio Píxel', 'design', 0),
  course('d0000000-0000-4000-8000-000000000002', 'Diseño de interfaces que se entienden', 'Estudio Píxel', 'design', 1850),
  course('d0000000-0000-4000-8000-000000000003', 'Marketing digital paso a paso', 'Escuela Impulso', 'business', 3500),
  course('d0000000-0000-4000-8000-000000000004', 'Inglés para el trabajo', 'Aula Global', 'languages', 0),
];

export function modulesFor(item) {
  const lesson = (number, title, body, previous) => ({
    id: `${item.id}-lesson-${number}`, activityKey: `lesson-${number}`, title, kind: 'text', body,
    prerequisiteKey: previous ? `lesson-${previous}` : null,
  });
  return [
    {
      id: `${item.id}-module-1`, title: 'Primeros pasos',
      lessons: [
        lesson(1, 'Bienvenida', `En este curso de "${item.title}" vas a aprender paso a paso. Este texto es de ejemplo.`),
        lesson(2, 'Lo básico', 'Aquí iría la explicación de los conceptos principales. Este texto es de ejemplo.', 1),
      ],
    },
    {
      id: `${item.id}-module-2`, title: 'Practica',
      lessons: [lesson(3, 'Tu primer ejercicio', 'Pon en práctica lo aprendido. Al terminar podrás pedir tu certificado.', 2)],
    },
  ];
}

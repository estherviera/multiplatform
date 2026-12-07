import type { CatalogTaxonomy, PublicCourse } from './catalog';

// Cursos inventados para poder ver el diseño sin servidor. App.tsx solo los usa en desarrollo
// y siempre con un aviso visible; no permiten matricularse.
export const sampleTaxonomy: CatalogTaxonomy = {
  categories: [
    { id: 'sample-programming', label: 'Programación' },
    { id: 'sample-design', label: 'Diseño' },
    { id: 'sample-business', label: 'Negocio' },
    { id: 'sample-languages', label: 'Idiomas' },
  ],
  topics: [],
};

const course = (
  id: string, title: string, companyName: string, categoryId: string, priceMinor: number,
): PublicCourse => ({
  id: `sample-${id}`, companyId: 'sample', companyName, title, categoryId, topicIds: [], priceMinor, currency: 'EUR',
});

export const sampleCourses: PublicCourse[] = [
  course('java', 'Java desde cero', 'Academia de ejemplo', 'sample-programming', 0),
  course('kotlin', 'Crea tu primera app con Kotlin', 'Código Abierto', 'sample-programming', 2900),
  course('ux', 'Diseño de interfaces que se entienden', 'Estudio Píxel', 'sample-design', 1850),
  course('color', 'Color y tipografía para pantallas', 'Estudio Píxel', 'sample-design', 0),
  course('marketing', 'Marketing digital paso a paso', 'Escuela Impulso', 'sample-business', 3500),
  course('english', 'Inglés para el trabajo', 'Aula Global', 'sample-languages', 1250),
];

export const sampleCovers: Record<string, { colors: [string, string]; icon: 'code-slash-outline' | 'color-palette-outline' | 'trending-up-outline' | 'language-outline' }> = {
  'sample-programming': { colors: ['#2B1B6B', '#6B45E0'], icon: 'code-slash-outline' },
  'sample-design': { colors: ['#6B1B5E', '#E0558F'], icon: 'color-palette-outline' },
  'sample-business': { colors: ['#0F4C5C', '#2BA89A'], icon: 'trending-up-outline' },
  'sample-languages': { colors: ['#8A3B12', '#F29A3F'], icon: 'language-outline' },
};

# Diseño de Nexora Expo

## Dirección visual

| Concepto | Composición y navegación | Aplicación al producto |
| --- | --- | --- |
| Índice editorial | Cabecera horizontal, búsqueda y filtros encima de una lista de cursos, títulos con serif y controles compactos. | Permite comparar tema, academia y precio de un vistazo. Las lecciones tienen un ancho de lectura propio y administración reúne listado y edición. |
| Cuaderno de estudio | Navegación lateral en escritorio, títulos manuscritos o de imprenta y páginas amplias con mucho espacio entre módulos. | Da protagonismo a la lectura. El catálogo y la gestión de varios cursos ocupan más espacio del necesario. |
| Mesa de trabajo | Barra lateral persistente, interfaz sans serif compacta, listado y panel de detalle simultáneos. | Agiliza la edición masiva de cursos. Impone la densidad de administración a quien solo quiere encontrar o retomar un curso. |

El índice editorial es la base de la aplicación. La cabecera verde oscuro enmarca la búsqueda, los cantos de las fichas admiten el acento validado de cada academia y el ámbar señala momentos concretos, como un certificado, la verificación o el editor abierto. Para administración, las filas compactas y los formularios agrupados mantienen visibles el objeto y la acción. En el catálogo se retiraron Inicio, que llevaba a la misma vista de exploración, y las entradas inactivas de Comunidad, Mensajes y Calendario.

## Tokens

Los valores compartidos se aplican desde `src/design.ts`.

| Token | Valor | Uso |
| --- | --- | --- |
| Fondo | `#F6F5EE` | Lienzo de las vistas y grupos subordinados. |
| Papel | `#FFFFFF` | Formularios, fichas y paneles de lectura. |
| Tinta | `#182D27` | Títulos, contenido y etiquetas de formulario. |
| Verde | `#145344` | Acciones primarias, selección y progreso. |
| Verde oscuro | `#102F28` | Cabecera de búsqueda y acceso. |
| Ámbar | `#F3CB70` | Borde de énfasis, aviso de no leídos y detalles sobre verde oscuro. |

Texto secundario `#4D6159`, texto sobre verde oscuro `#D5E4DB`, fondo seleccionado `#E4EDE6`, separadores `#C9D3CA`, contornos interactivos `#798D82` y error `#9B2B38`.

Georgia en web e iOS y la serif del sistema en Android identifican títulos, nombres de curso y lectura. Los controles y los metadatos usan la sans serif del sistema. Los títulos de cabecera pasan de 38 a 55 px en las composiciones anchas. Los nombres de curso usan 25 px, el cuerpo de lección 19 px con interlínea de 29 px y el texto secundario de 14 a 16 px.

## Composición y componentes

- Usa 16 px de margen lateral y un ancho máximo de 1240 px para el catálogo. Las fichas se organizan en una columna por debajo de 900 px y en dos por encima. La búsqueda pasa al lado del título cuando hay espacio desde 760 px.
- Agrupa nombre, academia y precio en la ficha. El favorito mantiene un objetivo táctil propio con el nombre del curso en su etiqueta accesible.
- Usa texto y subrayado para identificar la sección activa. En pantallas estrechas los destinos pueden ocupar más de una línea. Reserva las pastillas para filtros y estados breves.
- Aplica la acción verde sólida a la decisión principal. Los controles secundarios de administración tienen fondo blanco y contorno visible. Los campos tienen al menos 48 px de alto y los botones habituales 44 px.
- En las lecciones, limita el ancho de lectura y distingue el contenido del estado y de la acción de completar. El progreso combina porcentaje, recuento y barra accesible.
- En notificaciones, indica los mensajes sin leer con texto y una regla verde. Las preferencias tienen una fila por ajuste y muestran su valor con texto, icono y color.
- En administración, el editor se abre junto al listado a partir de 1150 px y como panel modal desplazable en tamaños inferiores. La apertura se realiza sin animación. Los grupos del temario y los de una lección tienen tratamientos distintos para que se entienda dónde se añade cada elemento.
- Mantén visibles el estado, el contexto y la siguiente acción en cargas, errores y pantallas vacías. Usa el foco nativo del navegador y conserva las etiquetas, roles y estados accesibles de los componentes.

# Diseño editorial de Nexora Android

La app nativa adapta el índice editorial de Expo del commit `d3f65c3`. La cabecera verde oscuro identifica las páginas de entrada y de detalle. La tipografía serif distingue títulos de pantallas, cursos y comunidades. Las fichas permiten recorrer listas extensas con encabezados legibles y sin sombras pesadas.

## Tema

| Uso | Color |
| --- | --- |
| Fondo de la aplicación | `#F6F5EE` |
| Papel de las fichas y formularios | `#FFFFFF` |
| Texto principal | `#182D27` |
| Acciones, selección y progreso | `#145344` |
| Cabeceras de acceso y catálogo | `#102F28` |
| Regla de énfasis en las cabeceras | `#F3CB70` |
| Texto secundario y sobre cabeceras oscuras | `#4D6159` y `#D5E4DB` |
| Selección, separadores y contorno de campos | `#E4EDE6`, `#C9D3CA` y `#798D82` |
| Texto y fondo de error | `#9B2B38` y `#F9E9EA` |

`NexoraTheme` asigna la paleta al esquema claro de Material 3. La serif del sistema se usa en los tamaños de 34, 28 y 23 sp para cabeceras, secciones y fichas. Controles, textos y metadatos usan la sans serif del sistema. El cuerpo de lectura usa 16 sp con interlínea de 24 sp. Se conservan las preferencias del sistema para la escala de texto.

## Componentes y adaptación a Android

- `MarcaNexora` identifica el acceso y la navegación principal. `BarraEditorial` reúne Atrás y las acciones propias de las pantallas de detalle. Se conservan los cinco destinos y sus rutas. La barra muestra «Grupos» para que la etiqueta de Comunidades quepa en teléfonos compactos, con el nombre completo en TalkBack.
- `CabeceraEditorial` combina título, contexto opcional y una regla ámbar. `TituloEditorial` se usa para secciones y vistas de trabajo. Ambos marcan los encabezados en el árbol de accesibilidad.
- `PanelEditorial` agrupa información y formularios con una superficie de papel y un contorno fino. `EstadoEditorial` distingue espera, lista vacía y falta de resultados. `AvisoEditorial` permite que TalkBack anuncie los cambios cuando termine de leer.
- Las fichas de cursos y comunidades usan un canto verde. En el listado de comunidades las columnas se adaptan desde un mínimo de 300 dp por ficha. El contenido tiene 16 dp de margen y un máximo de 920 dp. El acceso y los formularios mantienen anchos más reducidos.
- `ProgresoEditorial` combina texto con un indicador accesible. Las filas de lección muestran su estado y la acción de completar aparece en la lección seleccionada. El reproductor real conserva los controles de Media3 y su pausa al pasar a segundo plano.
- Los formularios de acceso, gestión y subida admiten desplazamiento con el teclado abierto. Los destinos usan los controles de Material y las acciones principales tienen un mínimo de 48 dp.

## Alcance funcional

La sesión, el progreso, los recursos y los vídeos siguen siendo locales. La app conserva los recorridos de catálogo, comunidades, cursos, administración y perfil. Las pantallas heredadas de vídeos, subida y reproducción reciben el tema editorial. Sus entradas siguen dependiendo de la navegación preexistente. Las capacidades exclusivas del cliente Expo, como los certificados, las notificaciones y la administración SaaS, quedan fuera de este cliente.

«Fundamentos de UX/UI» se abre desde Grupos → Pixel Academy → Cursos. Android consulta Room para mostrar todos los cursos y módulos sin conexión. `modulos` guarda la posición de cada módulo y `lecciones` referencia un módulo del mismo curso. `leccion_detalles` guarda el contenido didáctico disponible y `leccion_recursos` registra el orden, la indicación y la obligatoriedad de cada vínculo. El índice de la comunidad y las lecciones abren el mismo texto de `recursos`.

Room 5 conserva los módulos ya definidos y agrupa las lecciones anteriores sin módulo en «Contenido del curso». Los cursos creados desde Gestión reciben ese módulo inicial en la misma transacción. Las migraciones desde las versiones 1 a 4 conservan los registros existentes. Las fichas de recursos antiguas conservan los metadatos disponibles. Android guarda en Room los metadatos y las referencias de los vídeos locales, mantiene los archivos en el almacenamiento interno y guarda la sesión activa en DataStore.

La versión de esquema 6 amplía Fundamentos de UX/UI a cinco módulos y quince lecciones y conserva los identificadores y las marcas de las cuatro lecciones anteriores. El porcentaje se recalcula sobre el temario ampliado. El examen final se habilita al completar las lecciones, exige diez de doce aciertos y guarda cada intento en Room. El lector de recursos abre las referencias externas en el navegador; los materiales de práctica se pueden leer sin conexión.

El curso usa un proyecto original y enlaza las referencias aplicables dentro de las lecciones. [Double Diamond de Design Council](https://www.designcouncil.org.uk/resources/framework-for-innovation/) · [Heurísticas de Nielsen Norman Group](https://www.nngroup.com/articles/ten-usability-heuristics/) · [Pruebas moderadas del Service Manual](https://www.gov.uk/service-manual/user-research/using-moderated-usability-testing) · [WCAG 2.2](https://www.w3.org/TR/2023/REC-WCAG22-20231005/) · [Accesibilidad de Android](https://developer.android.com/develop/ui/compose/accessibility/api-defaults)

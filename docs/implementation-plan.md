# Nexora · Auditoría del repositorio y plan de implementación

> **Nota (2026-12-14):** el cliente Expo (`frontend/mobile`) se retiró y la app Android es el único cliente. Nexora ya no envía correos de confirmación, recuperación ni invitación. Las menciones a Expo y a esos correos en este documento son históricas. Estado actual: [demo-movil.md](demo-movil.md) y [demo-movil-verificacion.md](demo-movil-verificacion.md).

**Fase 0 · 22 de noviembre de 2026 · revisión local de `54c057f` y del árbol de trabajo.** Recomiendo reconstruir los adaptadores y los casos de uso multiempresa en el mismo proyecto Kotlin. El servicio actual puede seguir funcionando en loopback con sus pruebas durante la transición. Convertir su tabla de comunidades en la raíz de empresas asignaría propiedad y permisos sin evidencia.

Las reglas de producto confirmadas están en el [modelo de dominio](domain-model.md). El [ADR-001](decisions/ADR-001-kotlin-jdbc-identidad-rls.md) recoge las decisiones aceptadas tras esta auditoría. «Observado» indica evidencia en el repositorio, «requisito» una condición del encargo y «propuesta» una decisión pendiente de aprobación o prueba. La verificación ejecutada está en la [estrategia de pruebas](test-strategy.md). El [modelo de seguridad](security-model.md) define los permisos y el [modelo de amenazas](threat-model.md) prioriza los riesgos.

## Inventario y compatibilidad

| Área y evidencia | Comportamiento observado | Tratamiento recomendado |
|---|---|---|
| `backend/domain/Community.kt`, `application/CommunityUseCases.kt`, `CommunityRepository.kt` | Entidad UUID + nombre recortado de 1–100 caracteres. Crear, listar todo, buscar, renombrar y borrar por ID. Los puertos carecen de actor, empresa y curso. | Conservar paquete, sentido de dependencias, validación en dominio e inyección por constructor. Introducir puertos por caso de uso y ámbito autorizado. Mantener el contrato existente dentro de la demo. |
| `backend/adapter/http/CommunityHttpServer.kt`, `bootstrap/Main.kt` | JDK HttpServer solo en 127.0.0.1, puerto por entorno, Jackson, GET /health y CRUD /api/communities. Límite de cuerpo de 4096 bytes, UUID canónico, JSON con rechazo de tokens finales, 400/404/405/413, 500 genérico. Listado sin paginar, campos adicionales ignorados al extraer el nombre. | Reutilizar expectativas HTTP y errores estables. Arranque Ktor separado, rutas versionadas y DTO explícitos. La API SaaS nunca monta el CRUD local. Comprobar consumidores externos antes de retirar la demo. |
| `backend/adapter/persistence/SqliteCommunityRepository.kt` | Crea directorio y tabla al construir el repositorio. Tabla `communities(id TEXT PRIMARY KEY, name TEXT)`, ambos obligatorios. Parámetros en escrituras y búsqueda. Lista por rowid. Una conexión DriverManager por operación, borrado físico. | Conservar SQLite y datos locales. Separar aprovisionamiento, migraciones y conexión de solicitud. No reutilizar operaciones globales en PostgreSQL. |
| `frontend/android/.../data` | Room v2, siete entidades. Empresa usa clave de texto y contador de miembros. Curso tiene ID entero, empresaId y progreso global. Leccion contiene cursoId y completada. Recurso y Publicacion dependen de empresaId. Video contiene ruta local y autor por email. Usuario usa ID entero y email único. Relaciones lógicas sin FK de curso/tenant. | Mapear DTO/UUID remotos explícitamente. Progreso por inscripción, comunidad por curso y autores por principal. Las semillas, contadores, likes y etiquetas de autor son demostrativos. |
| `NexoraDatabase.kt`, DAOs y `NexoraRepository.kt` | Esquema sin exportar, fallback destructivo, precarga asíncrona. «Mis cursos» busca progreso > 0. Completar lección y recalcular curso son escrituras separadas con dos IDs. | No derivar inscripciones de esa consulta ni titularidad de un porcentaje. Preservar la BD instalada. Antes de cambiar Room, recuperar esquemas históricos o copias representativas y ensayar la actualización sin pérdidas. |
| `MainActivity.kt`, `AuthViewModel`, `SesionManager`, `NexoraViewModel`, pantallas | Login local con SHA-256 directo y sesión por email en DataStore. Toda cuenta local ve el destino Admin. La pestaña «Comunidades» abre empresas. Las pantallas consumen flujos de Room. | Conservar Compose, navegación y estados de presentación aprovechables. Separar sesión Auth, repositorios remotos y cachés por usuario. Rediseñar los destinos de empresa y comunidad de curso. |
| `VideoViewModel`, `PantallaSubir`, `PantallaReproductor`, manifiesto y reglas de backup | Copia de stream a archivo .mp4, reproducción desde archivo y listado local de vídeos. Permiso INTERNET, backup habilitado y ejemplos de exclusiones comentados. | Conservar selector y Media3. Introducir derechos de lectura y subida en servidor, acceso temporal, límites y limpieza de caché. Verificar restauración y cambio de cuenta en dispositivo. |
| Web, almacenamiento, contratos | No se encontró proyecto web, contrato OpenAPI, esquema PostgreSQL versionado ni integración Auth/Storage en el árbol de producto. Los contratos actuales se describen en Markdown. | Un contrato REST para dos clientes. Añadir React/TypeScript cuando estén probados los casos de uso correspondientes. |
| Build y CI | Dos builds Gradle independientes. La raíz solo incluye `:app`. El workflow Android ejecuta assembleDebug y test desde la raíz. El backend dispone de dos pruebas de integración. Android tiene una suma y una prueba instrumentada de nombre de paquete. | Añadir en su fase un job del build backend y otro de integración PostgreSQL. Los resultados de Android no validan el backend ni la seguridad. |

### Versiones y entorno

El wrapper declara Gradle 9.6.0 con checksum. El build backend declara Kotlin/JVM 2.2.10, bytecode 17, Jackson Databind 2.20.1, sqlite-jdbc 3.50.3.0 y kotlin-test/JUnit. Android declara AGP 9.5.1, plugin Compose 2.2.10, BOM 2026.02.01, KSP 2.3.14, Room 2.8.5, DataStore 1.1.4, Media3 1.6.1, minSdk 26 y compile/target 37. Sus opciones Java apuntan a 11. El workflow instala Java 17 y los criterios del daemon de la raíz piden toolchain 25. JVM del daemon, compilador y bytecode de la aplicación son requisitos distintos.

Estas son versiones declaradas. Para F1, resolver una combinación concreta de Kotlin, Ktor (BOM alineado para servidor y pruebas), biblioteca JOSE compatible con el algoritmo del proyecto, pgJDBC, HikariCP y Flyway con su módulo PostgreSQL. Registrar versiones resueltas, transitivas, versión del servidor PostgreSQL, requisitos de JVM y alertas aplicables. Compilar y ejecutar el conjunto en CI antes de fijarlo. El repositorio aún no proporciona ese conjunto validado. Mantener los cambios en el build independiente de backend. No adoptar un ORM hasta identificar una necesidad que JDBC parametrizado no cubra. [Integración JWT de Ktor](https://ktor.io/docs/server-jwt.html) · [Soporte PostgreSQL de Flyway](https://documentation.red-gate.com/flyway/reference/database-driver-reference/postgresql-database)

### Qué hacer con Community y los datos existentes

No hay FK entre SQLite y Room, ni relación entre `Community` y un futuro curso. Coincidencias de nombre, slug, email o número local no prueban equivalencia. Un curso objetivo requiere una empresa y una comunidad privada propia. Una comunidad histórica sin dueño verificable debe continuar en el sistema local hasta que se decida su destino.

1. Mantener el arranque y fichero heredados separados de los entornos SaaS. Conservar los tests de contrato, incluida la persistencia tras reapertura.
2. Si se solicita importación, inventariar con autorización origen, versión, recuentos y copias restaurables. Obtener correspondencia explícita de empresa, curso y titular para cada registro. Resolver registros ambiguos con su responsable. No importar hashes como credenciales ni progreso colectivo como notas individuales.
3. Ensayar con una copia en un entorno separado, registrar correspondencias de identificadores, comprobar recuentos y destinatarios y repetir sin duplicar. Aprobar corte y tratamiento de casos sin correspondencia antes de escribir datos reales. Durante reversión restaurar el acceso a la demo local y reconciliar escrituras nuevas sin sobrescribir historiales. No activar escritura doble por defecto.

El rastreo en fuentes Android no encontró un consumidor de `/api/communities`. La definición de la tabla y del identificador se puede contrastar directamente en [Community](../backend/domain/Community.kt) y el [adaptador SQLite](../backend/adapter/persistence/SqliteCommunityRepository.kt). En el dispositivo, [NexoraRepository](../frontend/android/src/main/java/com/example/nexora/data/NexoraRepository.kt) completa una lección por ID y recalcula el porcentaje del curso indicado por separado. El [reproductor](../frontend/android/src/main/java/com/example/nexora/ui/PantallaReproductor.kt) compara el email antes de mostrar el control de borrado, mientras que el repositorio recibe un Video sin volver a comprobar autoría. Estas diferencias importan al diseñar contratos consumibles por clientes independientes.

## Contradicciones y decisiones que condicionan la implementación

| Fuentes en tensión | Resolución recomendada | Momento de decisión |
|---|---|---|
| GUIA.md (retirada en diciembre de 2026) describía la navegación del reproductor como pantalla central y plantea añadir empresas y cursos. MainActivity arranca en Explorar tras el acceso y Room ya contiene ambas entidades. | Tomar navegación y entidades del código como línea base. Corregir la guía de recorridos cuando se integre el cliente. | F7. |
| README propone cuentas de API propias y comunidades con propietario. Dominio y encargo eligen Supabase Auth y comunidad de curso. | Interpretar README como hoja de ruta histórica. Delegar credenciales a Auth y actualizar README al introducir el nuevo modo de ejecución. | F1 para identidad, F6 para comunidades. |
| Skill técnica sugiere empezar por communities y usar auth.uid(). ADR y encargo especifican otras tres tablas y JDBC. | Seguir el encargo y ADR. Identidad transaccional explícita y tablas profiles, companies, company_memberships. | Requisito de F1–F2. |
| El ADR inicial abría Ktor/Spring y biblioteca de acceso SQL. | Resuelto tras Fase 0. Se aceptan Ktor, pgJDBC, HikariCP y Flyway. | Ensayo de integración en F1. |
| Modelo llama opcional a unlisted y opcional al responsable. El encargo incluye no listado y un responsable principal. | Incluir ambas capacidades en F3. Proponer exactamente un responsable al publicar y sustitución atómica. Determinar quién ve la ficha no listada, quién designa al responsable y diferencias con colaboradores. | Antes de rutas/policies F3. |
| «Alumno» frente a member y admin de empresa frente a editor | La matrícula concede derechos de alumno incluso externo, la membresía concede funciones internas. Una persona puede acumular relaciones verificadas. Admin de empresa solo edita si también tiene asignación editorial. | Confirmado en dominio. Definir si se precisan varios roles internos simultáneos antes de cerrar F2. |
| Moderadores en encargo frente a comunidad limitada a inscritos/formadores en ADR. Excepciones globales marcadas condicionales. | Proponer delegación explícita limitada al curso y a la cola de reportes. Definir concesión, lectura y revocación. Reservar operación global inicial a crear empresa. | F2 para plataforma, F6 para moderación. Nada implícito en chat. |
| Creación de curso exige formador y la asignación requiere curso. Crear empresa requiere auditoría, con solo tres tablas de negocio en F2. | Crear borrador y asignación del creador en la misma transacción, previa membresía activa. Para plataforma, acordar un destino de auditoría duradero y la entrega atómica antes de habilitar altas. Si requiere otra tabla técnica, aprobar alcance por separado. | F3 y antes del endpoint F2, respectivamente. |
| Privilegio de plataforma | UUID global único, MFA reciente y ejecutor de capacidad limitada aceptados. Recuperación y revocación definidas en el modelo de seguridad. | Probar antes de habilitar el alta. |

Otros acuerdos pendientes tienen una fecha límite funcional. Antes de F2, decidir provisión idempotente de perfiles, efectos de suspensión de empresa/membresía y campos visibles de miembros. Antes de F4, moneda, política de precios cambiados, cupos de invitación pagada, emisores, reingresos y descuentos. Antes de F5, retención de intentos, versiones, proveedor y límites de medios. Antes de F6, designación y sustitución de tutor, historial tras baja, reportes y retención de mensajes. Antes de F7, almacenamiento de sesión web, alcance offline y tratamiento de datos de instalaciones existentes. Antes de informes/exportación, acordar minimización, acceso a menores si procede, eliminación y retención. Documentar los acuerdos en dominio/ADR cuando se aprueben.

### Alternativas para las decisiones de mayor impacto

| Decisión abierta | Alternativas | Recomendación para revisión |
|---|---|---|
| Endpoint y pool de desarrollo | Conexión directa, pooler de sesión o pooler transaccional | Para Ktor persistente, probar primero directa si la red la admite y de sesión si solo hay IPv4. Adoptar modo transaccional solo tras validar driver y límites del proveedor. |
| Aprovisionamiento de profiles | Trigger de Auth o creación idempotente al primer uso autenticado | Preferir primer uso por el backend para desacoplar fallos de perfil del registro de Auth. Confirmar qué ocurre si un usuario aún sin perfil recibe una invitación. |
| Primera administración de una empresa | Se evaluaron designación durante el alta y activación posterior. | Aceptada designación de identidad verificada en el alta atómica. La empresa activa conserva al menos un administrador activo. |
| Precio y cupo de una invitación de pago | Reserva temporal al iniciar o validación final sin reserva | Preferir validación final bajo bloqueo y comunicar que el cupo aún está disponible, sin prometer una plaza. Acordar vigencia del precio mostrado y exigir nueva aceptación si se encarece. |
| Colaboración docente y tutorías | Derechos editoriales iguales o diferenciados por principal/colaborador. Historial compartido al cambiar tutor o conversación nueva | Proponer asignación explícita para cada curso, documentar quién puede publicar y preferir nueva conversación al reasignar. La empresa debe decidir las facultades de los colaboradores. |
| Contenido ya cursado | Recalcular automáticamente contra el temario actual o fijar revisión de matrícula | Preferir revisión fijada y equivalencias explícitas para traslados. Preservar notas y evidencias al archivar. |
| Archivos y datos sin conexión | Storage privado gestionado o proveedor compatible. Caché privada caducable o consumo conectado | Probar Storage privado del entorno académico y consumo conectado primero. Elegir proveedor y límites tras medir tamaño/egreso y comprobar autorización. El offline privado requiere condiciones de caducidad y revocación acordadas. |

## Secuencia y criterios de aceptación

Rutas futuras orientativas desde la raíz. Cada fila corresponde a una entrega independiente. Los números T de la [matriz](test-strategy.md) identifican pruebas que producirán evidencia.

| Fase | Depende de | Superficie principal y resultado | Condición de aceptación |
|---|---|---|---|
| 0. Auditoría | Repositorio y referencias | Cuatro documentos en docs/ | Inventario contrastado, diferencias explicadas, controles propuestos y pruebas pendientes identificados. |
| 1. Fundamentos | Decisiones de entorno e identidad | backend/build.gradle.kts, bootstrap, adapter/http, adapter/persistence, test, documentación y CI backend | Arranque separado, OpenAPI y errores, validación de JWT con el emisor de desarrollo, pool y transacción verificados en PostgreSQL, credenciales separadas. T01, T02, T07, T08 y T17 en su alcance de infraestructura. |
| 2. Modelo multiempresa | F1 y auth.users disponible | Futuras migraciones, puertos y adaptadores de perfiles, empresas y membresías | **2A (V2), 2B (V3 RLS), 2C.1 (API perfiles y consultas), 2C.2 (V4–V6 invitaciones, gestión de roles/suspensiones, sustitución atómica de admin y auditoría infalsificable), 2C.3A (autorizador del administrador global con MFA TOTP `aal2` + frescura `amr` y sesión viva), 2C.3B (V7 ejecutor SQL dedicado `app_platform`, endpoint `POST /api/v1/platform/companies` atómico/idempotente, rate limiting y auditoría) y 2C.3C (V8 endurecimiento adversarial de auditoría/correlación, `ClientIpResolver` con `NEXORA_TRUSTED_PROXIES`, defensa contra smuggling/payloads >8 KiB/inundación de auditoría y auditoría de catálogo PostgreSQL) implementados y verificados.** **2D completada:** auditoría integral y regresión de la fase 2 aprobadas en PostgreSQL y Supabase Auth locales. |
| 3. Cursos y catálogo | F2 aprobada | Dominio cursos, categorías, asignaciones, publicación, proyección pública y OpenAPI | Curso con empresa y formadores autorizados, principal al publicar, filtros por empresa/categoría/temática/precio, paginación. Verificar T09–T10, incluso ocultación al archivar. |
| 4. Inscripción y compra | F3 y decisiones comerciales | Casos de uso transaccionales, adaptadores de órdenes, invitaciones e inscripciones | T11–T13 en paralelo y tras reintento. Precio histórico, una concesión válida, ninguna en estados pendientes o terminales fallidos. |
| 5. Formación | Matrícula y asignación verificadas | Contenido versionado, intentos, calificaciones, materiales y Storage | T14–T15. Prerrequisitos y límites de intentos en servidor, progreso individual consistente y recuperación de historial tras nueva versión/archivo. |
| 6. Comunidad y chat | F3–F5, decisiones de moderación/tutor | Comunidad 1:1 de curso, posts, comentarios, reacciones, adjuntos, reportes y conversaciones | T15–T16. Elegir/asignar tutor según curso, revocar acceso y comprobar cada canal de lectura, escritura y eventos. |
| 7. Clientes | Contratos estabilizados por funcionalidad | frontend/android, futuro frontend/web, pruebas de contrato y UI | T17–T18. Dos clientes recorren acceso, catálogo, matrícula, vídeo, progreso y chat. Probar dos sesiones en el mismo dispositivo, reconexión y actualización de Room. |
| 8. Complementos | Datos y permisos F2–F7 | Informes, notificaciones, certificados, branding y auditoría | **8A–8F completada en rama `ale` (verificada el 6 de diciembre de 2026).** `V18`–`V21`, informes de solo lectura (`T19`), certificados inmutables ligados a revisión (`T20`), bandeja duradera de notificaciones in-app/preferencias (`T20`), branding estructurado seguro e integración en cliente Expo (`frontend/mobile/`, `T18`/`T20`). Excluidos push FCM/APNs, SMTP, prototipo heredado `frontend/android/` y ensayos de restauración de Fase 9. |
| 9. Verificación final | Entregas anteriores | Backend, Expo, Android, OpenAPI, dependencias y restauración | **Verificación local ejecutada.** Quedan el entorno alojado y el alcance completo de T18. Véase [evidencia y criterios de cierre](#fase-9--verificación-final). |

## Fase 2 · Cierre de la auditoría 2D

**2 de diciembre de 2026.** Pasaron las 11 pruebas unitarias y de rutas HTTP y las 21 pruebas de integración de fase 2, sin omisiones. Se usaron PostgreSQL 17 y Supabase Auth locales con datos de prueba. Flyway aplicó V1–V15 desde cero. También pasaron las dos pruebas de cursos incluidas en la suite de RLS.

Las dos pruebas de `Phase2IntegralAuditIntegrationTest` verificaron los flujos de cierre, incluidos el rechazo de invitaciones caducadas o revocadas, el alcance de la auditoría por empresa, el alta concurrente de perfiles y la reutilización del pool tras rollback. La regresión incluye el aislamiento entre empresas, la continuidad del último administrador y el alta de empresa con MFA.

La comprobación de claves foráneas de V2 se limitó a `profiles`, `companies` y `company_memberships`. Conserva la exigencia de `ON DELETE RESTRICT` en esas tablas y la referencia a `auth.users(id)`.

## Fase 3 · Incrementos versionados

La numeración `1.X` identifica los incrementos de esta fase. Cada versión corresponde a una entrega concreta del plan.

### Versión 1.1 · Caso de uso de borradores

`CreateDraftCourse` empieza la cobertura de T09. Un formador con membresía activa puede crear un borrador en una empresa activa. El puerto exige comprobar el permiso y guardar el borrador y su asignación en una sola operación. Pasaron 5 pruebas del caso de uso con repositorios de prueba. Cubren el alta con asignación, el rechazo entre empresas o por rol o estado, el título vacío y el fallo de persistencia.

### Versión 1.2 · Migración V9 y RLS

`V9__create_draft_courses.sql` define `courses` y `course_trainers`. Las claves compuestas garantizan que el curso, su creador y su formador correspondan a la misma empresa. La clave primaria de asignación evita duplicados. Las políticas RLS restringen la creación a formadores activos y la asignación al creador de su propio borrador. Queda pendiente aplicar la migración y verificar las políticas en PostgreSQL local.

### Versión 1.3 · Adaptador PostgreSQL transaccional

`PostgresDraftCourseRepository` usa el principal verificado y el gestor transaccional existente para consultar la membresía, aplicar la regla y guardar el curso y la asignación. La prueba de aceptación incluye el alta y el rechazo con el adaptador, y comprueba por SQL el aislamiento y el rollback. Queda pendiente ejecutarla con PostgreSQL y Supabase Auth locales y comprobar la concurrencia.

Con el entorno local y sus credenciales preparados:

```powershell
.\gradlew.bat -p backend test --tests "*MultitenantRlsIntegrationTest.draft and trainer assignment*" "-Dnexora.test.localPostgres=true" "-Dnexora.test.localCourses=true"
```

### Versión 1.4 · Ruta HTTP de creación de borradores

Ktor expone `POST /api/v1/companies/{companyId}/courses`. Recibe un título, usa el principal autenticado y devuelve `201 Created` con el identificador, la empresa, el título y el estado `draft`. El contrato está en [OpenAPI](openapi/nexora-saas-v1.yaml).

Pasaron las 4 pruebas de `CourseRoutesTest` sin Docker ni Supabase. Cubren `201` al crear, `400` para datos inválidos, `401` sin credenciales, `403` fuera de la empresa autorizada y `503` sin persistencia configurada. La prueba HTTP con PostgreSQL queda pendiente, al igual que la integración de fase 2 en este equipo. La publicación y el catálogo forman parte de incrementos posteriores.

### Versión 1.5 · Edición del título de un borrador

`EditDraftCourse` permite cambiar el título cuando el curso sigue en borrador, la empresa está activa y la persona tiene una membresía activa como formador y está asignada a ese curso. El puerto exige resolver el permiso y guardar el cambio en una sola transacción.

Pasaron las 5 pruebas de `EditDraftCourseTest` con un adaptador en memoria. Cubren la edición autorizada, el rechazo a un formador no asignado de la misma empresa, los roles o estados sin permiso, el aislamiento entre empresas y el rechazo de un título vacío. La persistencia y la política RLS se implementan en la versión 1.9. La ruta HTTP se incorpora en la versión 1.10.


### Versión 1.6 · Categorías, temáticas y formadores de un borrador

`ManageDraftCourse` permite que un formador activo asignado al borrador seleccione una categoría opcional y varias temáticas disponibles. Un administrador activo de la empresa puede asignar o retirar formadores y designar un único principal entre los formadores activos ya asignados. Si retira al principal, el borrador queda sin principal hasta una nueva designación. El puerto exige resolver el permiso y guardar cada cambio en una sola transacción.

Pasaron cinco pruebas con un repositorio en memoria. Cubren la clasificación, el rechazo de referencias y actores sin permiso, las asignaciones sin duplicados, la sustitución y retirada del principal y el aislamiento entre empresas. La persistencia y las rutas se incorporan en la versión 1.11.


### Versión 1.7 · Publicar y archivar cursos

El caso de uso `ChangeCoursePublication` pasa de borrador a publicado con visibilidad pública, no listada o privada, y de publicado a archivado. El borrador comienza con visibilidad privada. Para este incremento se adopta que solo el formador principal, con asignación y membresía activas, puede publicar o archivar. Publicar sin principal activo devuelve un conflicto. El puerto exige guardar la transición bajo una transacción serializada.

### Versión 1.8 · Catálogo público

`ListPublicCourses` proyecta únicamente metadatos de cursos públicos publicados de empresas activas. Filtra por empresa, categoría, temática y rango inclusivo de precio en unidades menores. Un rango requiere indicar la moneda. Aplica los filtros antes de paginar y usa un orden estable por identificador. El catálogo consulta el estado de cada curso al listar, por lo que un archivado desaparece en la siguiente consulta.

Pasaron las 5 pruebas de `CoursePublicationAndCatalogTest` sin Docker ni Supabase. Cubren la publicación y archivado, el principal y los permisos, la exclusión de cursos no públicos y los filtros con paginación. La persistencia y las rutas se incorporan en las versiones 1.12 y 1.13.


### Versión 1.9 · Persistencia de la edición del título

La migración `V10__allow_assigned_trainers_to_edit_draft_titles.sql` permite actualizar únicamente la columna del título de un borrador, con RLS para formadores activos asignados. `PostgresDraftCourseEditor` bloquea el borrador durante la comprobación y escritura, y utiliza la identidad de la transacción existente.

La prueba PostgreSQL de persistencia de cursos verifica el cambio guardado por el formador asignado, el rechazo a un segundo formador activo de la misma empresa y que RLS también rechaza su actualización directa. El grupo usa el comando documentado en la versión 1.3 y aplica V10 mediante Flyway. Queda pendiente ejecutar esa integración local. La ruta HTTP se incorpora en la versión 1.10.


### Versión 1.10 · Ruta HTTP de edición de borradores

Ktor expone `PATCH /api/v1/companies/{companyId}/courses/{courseId}` con un título JSON. Usa el principal autenticado y el editor PostgreSQL de 1.9. Una edición autorizada devuelve `200 OK` con el borrador actualizado. El contrato está en [OpenAPI](openapi/nexora-saas-v1.yaml).

Pasaron las 5 pruebas de `EditCourseRoutesTest` con un editor en memoria, sin Docker ni Supabase. Cubren la edición autorizada, el rechazo con `403` a un formador no asignado de la misma empresa sin cambios en el título, el aislamiento entre empresas, la validación con `400`, la autenticación con `401` y la persistencia sin configurar con `503`. Queda pendiente comprobar la ruta contra PostgreSQL y Supabase Auth locales.


### Versión 1.11 · Clasificación y equipo docente en PostgreSQL

V11 añade las referencias de categorías y temáticas, las relaciones de cada curso y la referencia al formador principal. La clave foránea garantiza que el principal está asignado al mismo curso. La taxonomía inicial es compartida y se consulta por la API. El formador asignado clasifica su borrador y la administración de la empresa gestiona las asignaciones y el principal. PostgreSQL resuelve la identidad y bloquea empresa, curso y membresías relevantes cuando aplica un cambio. El rol de ejecución no recibe permisos de escritura general sobre estas columnas ni tablas.

### Versión 1.12 · Publicación y archivado en la API

V11 guarda el estado, la visibilidad y el precio en unidades menores. El formador principal activo puede publicar un borrador como público, no listado o privado y archivar un curso publicado. El precio predeterminado es cero en EUR. Las operaciones y sus respuestas están en [OpenAPI](openapi/nexora-saas-v1.yaml).

### Versión 1.13 · Catálogo público y cierre de la implementación de fase 3

`GET /api/v1/catalog/courses` consulta una proyección PostgreSQL de cursos públicos publicados de empresas activas. Incluye la empresa, categoría, temáticas y el precio sin campos internos. PostgreSQL aplica filtros por empresa, categoría, temática y precio antes de paginar. El archivado retira el curso de la siguiente consulta. `GET /api/v1/catalog/taxonomy` lista los identificadores y nombres para clasificación y filtros.

La suite básica verifica las reglas y las rutas HTTP con dobles de prueba. En una base PostgreSQL embebida desechable se aplicaron V1–V11 con roles no privilegiados y se verificaron edición, clasificación, asignación, publicación y archivado. El contrato OpenAPI se analizó y se comprobaron sus referencias. La integración con Supabase Auth y PostgreSQL locales pasó con datos desechables.

Tras preparar el entorno y cargar las credenciales locales según la guía del backend, ejecuta:

```powershell
.\gradlew.bat -p backend test
.\gradlew.bat -p backend test --tests "*MultitenantRlsIntegrationTest" "-Dnexora.test.localPostgres=true" "-Dnexora.test.localCourses=true"
```

En el informe de Gradle, confirma que las pruebas de cursos figuran como ejecutadas y aprobadas.

### Versión 1.14 · Corrección: sustitución del principal en cursos publicados

En la revisión de la fase 3 se detectó un bloqueo. Solo el formador principal puede archivar, y la sustitución del principal estaba limitada a borradores. Si el principal de un curso publicado perdía su membresía activa, nadie podía archivar el curso ni designar otro principal.

`V12__allow_primary_trainer_replacement_on_published_courses.sql` y `ManageDraftCourse` permiten ahora que la administración de la empresa asigne formadores y sustituya al principal también en cursos publicados. Clasificar y retirar formadores siguen limitados a borradores, y un curso archivado no admite cambios. La prueba `ManageDraftCourseTest` cubre la sustitución en un curso publicado y los rechazos. Dos administradores asignaron en paralelo al mismo formador con conexiones independientes. La asignación quedó registrada una sola vez. Un administrador de otra empresa recibió una denegación. Con el principal anterior suspendido, el administrador de la empresa pudo sustituirlo y el nuevo principal pudo archivar el curso. Pasaron 32 pruebas unitarias y de rutas HTTP y 3 pruebas de integración de cursos.

## Fase 4 · Incrementos versionados

La numeración `2.X` identifica los incrementos de esta fase.

### Decisiones comerciales adoptadas por defecto

La fase dependía de decisiones comerciales abiertas. Para avanzar se adoptan estas opciones, que conviene confirmar o cambiar antes de un despliegue real:

| Decisión abierta | Opción adoptada |
|---|---|
| Moneda | La del curso, fijada al publicar (EUR por defecto). Sin conversión. |
| Precio mostrado frente a precio cobrado | La orden guarda una instantánea del precio y la moneda del curso al crearse y no cambia después. Hoy el precio no puede modificarse tras publicar, así que no hay que pedir una nueva aceptación. |
| Descuentos | Ninguno. Solo hay precio completo o invitación gratuita (100 %). |
| Emisores de invitaciones | Solo la administración activa de la empresa del curso, sobre cursos publicados. |
| Cupo de una invitación de pago | Validación al canjear y de nuevo al confirmar. La plaza se consume solo al completar el pago, bajo bloqueo. Sin reserva temporal. |
| Duración y cupo por defecto | 14 días y un uso. Máximo 365 días y 10 000 usos. Una invitación con destinatario tiene un único uso. |
| Reinscripción | Una inscripción activa por curso y usuario, y como máximo una orden completada por comprador y curso. Las bajas se definirán más adelante. |
| Simulador de pago | Aprueba siempre por defecto. Es un puerto (`PaymentSimulator`) sustituible en pruebas o en una pasarela futura. |

### Versión 2.1 · Casos de uso

`EnrollmentService` ejecuta cada flujo en una transacción autenticada y serializa por comprador y curso. Un curso público gratuito se matricula sin orden. Una compra simulada se crea en estado pendiente con el precio del servidor y se repite por `Idempotency-Key`. Una clave reutilizada con otro cuerpo devuelve un conflicto. Una segunda clave sobre el mismo curso recupera la orden pendiente en lugar de abrir otro cobro. Solo la confirmación por el simulador concede la inscripción, y los estados terminales no se reabren. Las invitaciones devuelven el código una sola vez y guardan su digest. Las gratuitas matriculan al canjear. Las de pago abren una orden y consumen su plaza al completarse.

Pasaron 16 pruebas de `EnrollmentServiceTest` con un almacén en memoria que deshace la transacción ante un error. Cubren las reglas de T11, T12 y T13.

### Versión 2.2 · Migración V13 y adaptador PostgreSQL

`V13__enrollments_simulated_orders_and_course_invitations.sql` crea `course_invitations`, `course_invitation_redemptions`, `simulated_orders` y `enrollments` con RLS denegada por defecto. Una inscripción solo se crea con `grant_enrollment`, que exige la prueba de su origen para la identidad actual. Un trigger valida que el precio de una orden coincide con el del curso y que una orden solo pasa una vez de pendiente a un estado terminal. Los índices únicos parciales garantizan una inscripción activa por curso y usuario, y como máximo una orden pendiente y una completada por comprador y curso. `lock_course_offer` bloquea empresa y curso en el mismo orden que `lock_course_change`.

`PostgresEnrollmentRepository` traduce las violaciones de invariantes a errores estables (`profile_required`, `concurrent_change`, `offer_changed`, `enrollment_forbidden`). Un usuario necesita perfil antes de matricularse o comprar.

### Versión 2.3 · Rutas HTTP

Las rutas y sus contratos están en [OpenAPI](openapi/nexora-saas-v1.yaml), con la etiqueta `Enrollments`. El código de invitación viaja en el cuerpo y nunca en la URL, para que no aparezca en los logs. Pasaron las 5 pruebas de `EnrollmentRoutesTest`.

### Versión 2.4 · Concurrencia en compras e invitaciones

El canje bloquea primero la oferta del curso y después la invitación, en el mismo orden que la confirmación del pago.

Pasaron 21 pruebas unitarias y de rutas HTTP y 2 pruebas de integración de fase 4 tras aplicar V1–V15 en PostgreSQL con Supabase Auth locales. Con conexiones independientes, dos claves concurrentes sobre el mismo curso recuperaron una única orden con el precio del servidor. La carrera entre confirmación y cancelación dejó un único estado terminal y solo concedió una matrícula si se completó el pago. Al competir dos compradores por la última plaza de una invitación pagada, se completó una sola orden y se consumió un solo cupo. Las pruebas se ejecutan con el mismo comando de integración de la fase 3.

### Pendiente en la fase 4
- Confirmar o cambiar las decisiones comerciales de la tabla anterior.
- La lectura del contenido protegido por inscripción (resto de T11) corresponde a la fase 5.

## Fase 5 · Incrementos versionados

La numeración `3.X` identifica los incrementos de esta fase. Cubre T14 (aprendizaje) y la primera entrega de T15 (archivos privados).

### Decisiones adoptadas por defecto

| Decisión abierta | Opción adoptada |
|---|---|
| Versiones del temario | Cada publicación crea una revisión numerada e inmutable. Una corrección es una revisión nueva. Cada lección tiene un `activityKey` estable entre revisiones y un identificador propio en cada revisión. |
| Revisión de cada alumno | Se fija la revisión vigente en el primer acceso al curso. Las correcciones posteriores no cambian su temario, su denominador ni su historial. No hay migración automática entre revisiones. |
| Quién publica el temario | Cualquier formador activo asignado al curso, en borrador o publicado. Un curso archivado conserva su último temario. |
| Tipos de lección | Texto, con un enlace externo `https` opcional, y ejercicio de opción múltiple corregido automáticamente. La corrección manual queda para más adelante. Los vídeos y archivos se adjuntan por separado. |
| Intentos y nota | De 1 a 20 intentos por ejercicio. Nota en porcentaje entero, redondeada hacia abajo. Aprobar completa la lección y no se puede volver a intentar. Los intentos fallidos se conservan. |
| Curso archivado | El alumnado sigue viendo el temario, su progreso y sus intentos, pero no puede registrar avances nuevos. |
| Formadores como alumnos | Un formador necesita inscripción para registrar su propio progreso. |

### Versión 3.1 · Casos de uso

`LearningService` publica revisiones, abre el curso para el alumno, completa lecciones e intenta ejercicios. Valida los prerrequisitos al escribir, limita los intentos bajo bloqueo de la inscripción y calcula el progreso sobre la revisión fijada. El cliente nunca envía porcentajes ni notas. Pasaron 8 pruebas de `LearningServiceTest` con un almacén en memoria que deshace la transacción ante un error.

### Versión 3.2 · Migración V14 y adaptador PostgreSQL

`V14__syllabus_revisions_and_learning_progress.sql` crea `course_revisions`, `revision_modules`, `revision_lessons`, `enrollment_revisions`, `lesson_completions` y `exercise_attempts` con RLS denegada por defecto. Las revisiones solo admiten inserción. Las claves foráneas compuestas atan cada avance e intento a la inscripción, a su revisión fijada y a una lección de esa misma revisión. Los triggers exigen curso publicado, prerrequisito completado e intento aprobado para cerrar un ejercicio. También serializan los intentos, exigen números consecutivos dentro del máximo y recalculan la nota en la base de datos. `PostgresLearningRepository` devuelve la nota que guarda PostgreSQL.

### Versión 3.3 · Rutas HTTP

Las rutas están en [OpenAPI](openapi/nexora-saas-v1.yaml) con la etiqueta `Learning`. El alumnado nunca recibe la opción correcta. Pasaron las 4 pruebas de `LearningRoutesTest`.

### Versión 3.4 · Archivos privados de lecciones

V16 guarda los metadatos separados del objeto. El formador activo asignado puede adjuntar PNG, JPEG, PDF o MP4. El alumnado con matrícula activa accede a los archivos de la revisión fijada. Ktor comprueba tipo y tamaño, reserva la cuota y analiza los bytes con ClamAV antes de que Supabase Storage reciba el objeto. Solo se listan archivos publicados y la API comprueba el permiso antes de firmar un enlace de 60 segundos.

Límites iniciales de desarrollo. Hasta 5 MiB por archivo, cinco archivos por destino y 50 MiB por curso sumando lecciones, publicaciones y mensajes. La prueba de V14 con dos conexiones confirmó el rechazo del segundo intento al alcanzar el máximo. Las pruebas nuevas de medios cubrieron escaneo rechazado, errores del proveedor, acceso revocado y el protocolo de firma con un servidor simulado. Las pruebas PostgreSQL de V16 comprobaron los permisos y la cuota por destino.

### Pendiente en la fase 5

- Probar el flujo desplegado con un bucket privado real y ClamAV con firmas actualizadas, incluyendo caducidad y descarga desde los clientes.
- Acordar tamaños, duración de vídeo, retención y cuotas de producción. Implementar subida reanudable y limpieza de reservas huérfanas tras fallos inciertos del proveedor.
- Consultas de progreso y notas para la administración de la empresa (fase 8) y equivalencias entre revisiones para trasladar alumnos.
- Confirmar o cambiar las decisiones de la tabla anterior.


## Fase 6 · Incrementos versionados

La numeración `4.X` identifica los incrementos de esta fase. Cubre T16 (comunidad y chat) en su parte de dominio, persistencia y API. La versión 4.4 añade adjuntos privados, eventos de chat y avisos en la aplicación.

### Decisiones adoptadas por defecto

| Decisión abierta | Opción adoptada |
|---|---|
| Quién participa | Cada curso tiene una única comunidad. Leen y escriben el alumnado con inscripción activa y los formadores activos asignados al curso. Quien no participa recibe el mismo 404 que si el curso no existiera. |
| Moderación | Los formadores asignados moderan. El autor puede retirar lo suyo. Retirar no borra: la fila y su texto se conservan como prueba, pero la API deja de devolver el texto y el autor. |
| Estructura | Publicaciones con título y comentarios con un solo nivel. Texto de hasta 10 000 caracteres en publicaciones y 4 000 en comentarios. Sin edición: se retira y se vuelve a publicar. |
| Adjuntos | Hasta 5 enlaces `https` sin credenciales por contenido y hasta 5 archivos privados, sujetos a la cuota de T15. |
| Reacciones | Tres tipos (`like`, `useful`, `insightful`). Una por persona, contenido y tipo. Se añaden y quitan de forma idempotente. El cliente solo recibe totales y sus propias reacciones. |
| Reportes | Cualquier participante reporta contenido ajeno visible, una vez. Los formadores los descartan o retiran el contenido. No hay sanciones automáticas ni suspensión de personas. |
| Curso archivado o empresa suspendida | La comunidad y las conversaciones siguen legibles y no admiten contenido nuevo, ni reacciones ni reportes. Retirar contenido sigue permitido. |
| Tutor | Cada alumno abre una conversación 1:1 con un formador activo asignado, por defecto el principal. Puede abrir una por tutor. Reabrir devuelve la misma. |
| Revocar acceso | Si el formador deja de estar activo y asignado, pierde el acceso de inmediato. El alumno conserva el historial en lectura y nadie puede escribir. Sin inscripción activa tampoco se accede. |
| Mensajes | Texto de hasta 4 000 caracteres, inmutables y numerados de forma consecutiva por la base de datos. El cliente puede consultar con `after` o recibir eventos SSE reanudables. |
| Lectura | Cada persona tiene una marca de lectura que solo avanza y no supera el último mensaje. La lista de conversaciones devuelve los mensajes sin leer. |

### Versión 4.1 · Casos de uso

`CommunityService` gestiona publicaciones, comentarios, reacciones, retirada, reportes y su resolución. `TutorChatService` abre conversaciones, envía mensajes, los lista por cursor y mueve la marca de lectura. Cada escritura vuelve a comprobar el rol bajo bloqueo compartido del curso. Pasaron 10 pruebas de `CommunityServiceTest` y 7 de `TutorChatServiceTest`, con almacenes en memoria que deshacen la transacción ante un error.

### Versión 4.2 · Migración V15 y adaptadores PostgreSQL

`V15__course_community_and_tutor_chat.sql` crea `community_items`, `community_reactions`, `content_reports`, `tutor_conversations`, `tutor_messages` y `tutor_conversation_reads` con RLS denegada por defecto. `app_runtime` solo inserta contenido, reportes, conversaciones y mensajes. Retirar y resolver pasan por funciones `SECURITY DEFINER` que exigen ser autor o formador del curso. Las claves foráneas compuestas atan cada reacción y reporte al curso de su contenido, y cada comentario a una publicación de su mismo curso. Los triggers impiden reaccionar, comentar o reportar contenido retirado, reportar el propio y abrir una conversación sin inscripción o tutor vigentes. Otro trigger numera cada mensaje bajo bloqueo de la conversación y otro mantiene la marca de lectura monótona. `PostgresCommunityRepository` y `PostgresTutorChatRepository` traducen los errores de la base de datos a errores estables.

### Versión 4.3 · Rutas HTTP

Las rutas están en [OpenAPI](openapi/nexora-saas-v1.yaml) con la etiqueta `Community`. El texto y el autor de lo retirado nunca llegan al cliente, que tampoco envía roles, totales ni números de mensaje. Pasaron las 5 pruebas de `CommunityRoutesTest`.

### Versión 4.4 · Adjuntos, avisos de chat y moderación concurrente

V16 reutiliza los archivos privados para publicaciones, comentarios y mensajes. El autor puede adjuntar a su propio contenido mientras siga autorizado. La retirada de un contenido o del acceso del tutor impide pedir nuevas firmas. Los enlaces emitidos conservan su validez hasta 60 segundos.

El chat emite eventos SSE autenticados desde un cursor de mensajes y reevalúa la participación en cada consulta. Las conexiones son acotadas y reanudables. El resumen de avisos devuelve los contadores sin leer de las conversaciones visibles. Las escrituras de publicaciones, comentarios, mensajes y reportes tienen un límite compartido inicial de 30 por minuto por usuario y 600 por instancia.

V17 serializa la retirada de un contenido con las altas de comentarios, reacciones y reportes. En PostgreSQL local pasaron las pruebas con dos conexiones de numeración de mensajes y retirada frente a un comentario concurrente, además de las consultas de solo lectura y las de autorización de adjuntos. Las pruebas HTTP cubrieron la reanudación del chat, los avisos privados, el rechazo a no participantes y el límite de frecuencia.

### Pendiente en la fase 6

- Conectar los avisos al cliente y acordar si se requieren avisos push o externos, además de medir y definir límites distribuidos para varias instancias.
- Sanciones o silenciado de personas, apelaciones y exportación de pruebas de moderación.
- Qué ocurre con las conversaciones si el curso cambia de tutor principal (hoy siguen con su tutor mientras esté asignado).
- Confirmar o cambiar las decisiones de la tabla anterior.

## Fase 7 · Primer recorrido móvil

El cliente [React Native de Nexora](../frontend/mobile/README.md) usa Expo y TypeScript para Android e iOS. Su primera pantalla consulta `GET /api/v1/catalog/courses` y `GET /api/v1/catalog/taxonomy`. Muestra cursos públicos, empresa, precio y filtros por categoría y temática. Incluye paginación y estados de carga, error y catálogo vacío.

Pasaron cuatro pruebas del cliente y la comprobación de TypeScript. Expo exportó los paquetes de JavaScript para Android e iOS. Una prueba contra Ktor y PostgreSQL desechables confirmó el filtrado y la paginación de 13 cursos públicos y la exclusión de cursos privados, archivados y en borrador.

El cliente ya permite registrar cuentas e iniciar y cerrar sesión con Supabase Auth. En local se comprobó que la cuenta persiste después de reiniciar PostgreSQL y que Ktor acepta el token en la ruta de identidad. Quedan pendientes los recorridos autenticados de matrícula, aprendizaje y chat.

### Próximos incrementos

| Incremento | Alcance | Criterio de aceptación |
| --- | --- | --- |
| 7A · Base de desarrollo | Establecer Expo como cliente principal del SaaS, documentar el arranque y añadir comprobaciones automáticas. | La guía enlaza el arranque de catálogo desde una copia limpia. GitHub Actions ejecuta las pruebas del backend, las de Expo y TypeScript en cada PR. |
| 7B · Sesión con Ktor | Usar la sesión de Supabase para consultar la identidad en Ktor y gestionar expiración y cierre de sesión. | Una cuenta activa obtiene su identidad de Ktor. Una sesión expirada se recupera o pide volver a entrar. Tras cerrar sesión, se limpian los datos de la cuenta en el cliente. |
| 7C · Matrícula gratuita | Matricular desde el catálogo y mostrar las inscripciones en «Mis cursos». | Un curso gratuito aparece en «Mis cursos» tras matricularse. Repetir la acción conserva una sola inscripción y un fallo de conexión permite reintentar. |
| 7D · Lección y progreso | Abrir el temario, mostrar una lección y guardar progreso con la API existente. | El progreso guardado reaparece al volver a abrir la app. Una segunda cuenta sin matrícula queda fuera del contenido protegido. |

Cada incremento se cierra con un commit descriptivo que incluye solo los cambios de esa entrega.
Cada incremento requiere pruebas de regresión proporcionales y resultados registrados en el plan. El cierre del
recorrido de alumno requiere una ejecución en Expo con Ktor, PostgreSQL y Supabase Auth en un entorno desechable.
Después del recorrido gratuito se planificarán los archivos privados, la comunidad y el chat con tutor.

### Verificación de 7B

Expo consulta `GET /api/v1/auth/me` con el token de Supabase tras iniciar sesión o recibir una sesión al registrarse. Solo muestra la cuenta cuando la identidad de Ktor coincide con la del usuario de Supabase. Si el registro exige confirmación por correo, la verificación espera al inicio de sesión.

Un `401` limpia la sesión local y pide volver a entrar. Ante un fallo de red o un `503`, la sesión sigue en memoria y la verificación se puede repetir desde el catálogo. Cerrar sesión borra la cuenta de inmediato y descarta las respuestas de identidad pendientes.

Las 16 pruebas de Expo y la comprobación de TypeScript pasaron. Las regresiones cubren la identidad tras acceso y registro, el rechazo, el reintento, la respuesta inválida y el cierre con una petición pendiente.

Con Ktor y Supabase Auth locales, se probaron los módulos del cliente por HTTP. Ktor verificó el token del registro y del inicio de sesión, devolvió `401` al recibir un token inválido y aceptó la solicitud previa CORS de Expo web. También se comprobó que el cliente limpia la cuenta al salir. Esta ejecución queda registrada como prueba de los módulos del cliente y del contrato HTTP. La comprobación visual en navegador o emulador queda pendiente.


### Verificación de 7C

Expo permite matricularse desde el detalle de un curso público gratuito y consultar el listado paginado en «Mis cursos». Usa la sesión verificada de 7B. Un `401` limpia la cuenta y las solicitudes pendientes dejan de actualizar la vista al salir o cambiar de sesión. Los fallos temporales permiten reintentar.

Ktor incluye `courseTitle` en la lista solo cuando el curso figura en la vista del catálogo público. Conserva los campos anteriores y devuelve la matrícula aunque el título no esté disponible. La primera matrícula gratuita crea el perfil básico de la identidad autenticada en la misma transacción si todavía falta. La consulta reutiliza RLS y la vista pública sin migraciones nuevas.

Pasaron 21 pruebas de Expo, TypeScript y la suite por defecto del backend. Con Ktor, PostgreSQL local actualizado a V17 y Supabase Auth se comprobó la primera matrícula de una cuenta sin perfil, las respuestas `201` y `200` con el mismo identificador y el aislamiento entre dos cuentas. En Expo web, «Java desde cero» apareció en «Mis cursos», siguió allí tras volver a iniciar sesión y el listado de la segunda cuenta quedó vacío.

### Verificación de 7D

En Expo, «Mis cursos» abre la revisión del temario que Ktor fija para la matrícula. El alumno puede leer y completar lecciones de texto, consultar su avance y ver el historial de un curso de solo lectura. La interfaz indica los prerrequisitos pendientes. La sesión de 7B protege las solicitudes y descarta las respuestas de una cuenta que ya salió.

La semilla local de «Java desde cero» publica dos lecciones con un prerrequisito. Se ejecutó dos veces sobre PostgreSQL y quedó una sola revisión con dos lecciones. Se corrigió el orden de los parámetros JDBC que impedía fijar la revisión en el primer acceso, sin cambiar el contrato ni añadir una migración.

Pasaron las 27 pruebas de Expo, TypeScript y la suite por defecto del backend (141 aprobadas, 29 omitidas). La nueva regresión de aprendizaje pasó en una ejecución aparte con PostgreSQL y Supabase Auth locales.

En Expo web, el avance pasó de 0 % a 50 %, se habilitó la segunda lección y el 50 % reapareció al cerrar y volver a iniciar sesión. La segunda cuenta vio «Mis cursos» vacío. Las rutas de Ktor devolvieron 50 % al repetir la misma finalización, `409` al intentar completar la segunda lección antes de la primera y `404` para lectura y escritura con la cuenta sin matrícula.

### Cierre del primer recorrido del alumno en Android

El 5 de diciembre de 2026 se ejecutó el recorrido en un emulador Pixel 4 con Android 17 y Expo Go (SDK 58), conectado a Ktor, PostgreSQL 17 y Supabase Auth locales. Una cuenta nueva se matriculó en «Java desde cero», abrió el temario desde «Mis cursos» y completó «Hola, mundo». La pantalla pasó de 0 % a 50 % y habilitó «Variables en Java». Tras cerrar y volver a iniciar sesión con la misma cuenta, el temario volvió a mostrar 50 %. Una segunda cuenta sin matrícula vio «Aún no tienes matrículas» en «Mis cursos».

La conexión a Ktor por `10.0.2.2:8080` agotó el tiempo de espera en este emulador. Se completó la prueba usando `adb reverse` para los puertos 8080 y 55421 y apuntando Expo a `127.0.0.1`. Los pasos para reproducirlo están en la [guía de Expo para Android](../frontend/mobile/README.md#probar-en-android-studio).

También pasaron las 27 pruebas de Expo y la comprobación de TypeScript.

## Fase 8 · Incrementos versionados

### Versión 8A · Branding estructurado de empresa

La migración `V18__company_branding.sql` introduce `nexora.company_branding` con restricciones estrictas para texto plano sin etiquetas HTML ni caracteres de control, colores hexadecimales `#RRGGBB` normalizados y rutas relativas de activos sin *traversal* ni esquemas arbitrarios. El rol `app_runtime` queda sujeto a RLS: lectura para miembros activos de empresas activas y escritura por columna restringida a `company_admin` activo, con auditoría automática infalsificable en `nexora.audit_events` (`company.branding_updated`).

Además, V18 amplía de forma retrocompatible `nexora.public_course_catalog` y añade `nexora.public_company_branding` (`security_barrier = true`), proyectando los atributos configurados solo cuando la empresa está activa y tiene cursos públicos publicados. Ktor expone `GET/PUT /api/v1/companies/{companyId}/branding` y `GET /api/v1/catalog/companies/{companyId}/branding`, descritos en [OpenAPI](openapi/nexora-saas-v1.yaml).

En PostgreSQL 17.11 y Supabase Auth locales, con Flyway `V1`–`V18` validado (`validated=18`), pasaron las **174 pruebas en 39 suites del backend** (`0` fallos, `0` errores, `0` omitidas, incluyendo `CompanyBrandingRoutesUnitTest`, `CompanyBrandingIntegrationTest` y `PlatformAdversarialSecurityTest`) y las **27 pruebas de Expo + `tsc --noEmit`**.

### Versión 8B · Informes académicos de solo lectura y auditoría (`T19`)

La migración `V19__company_reports_and_audit_queries.sql` añade índices de apoyo y funciones `SECURITY DEFINER` con `search_path = pg_catalog` exclusivas para `app_runtime` (`course_exists_in_company`, `can_read_course_report`, `report_company_overview`, `report_company_active_learners` y `report_course_progress`) que calculan estadísticas y calificaciones agregadas en solo lectura sin exponer correos electrónicos, mensajes privados de tutoría ni respuestas correctas, dejando un evento durable en `nexora.audit_events` (`report.company_overview_viewed` y `report.course_progress_viewed`) por cada consulta.

Ktor expone `GET /api/v1/companies/{companyId}/reports/overview`, `GET /api/v1/companies/{companyId}/courses/{courseId}/reports/progress` (restringido a `company_admin` o `trainer` asignado) y `GET /api/v1/companies/{companyId}/audit-events` (solo `company_admin` sobre su empresa bajo RLS), descritos en [OpenAPI](openapi/nexora-saas-v1.yaml).

En PostgreSQL 17.11 y Supabase Auth locales, con Flyway `V1`–`V19` validado (`validated=19`), pasaron las **178 pruebas en 41 suites del backend** (`0` fallos, `0` errores, `0` omitidas, incluyendo `CompanyReportingRoutesUnitTest` y `CompanyReportingIntegrationTest`) y las **27 pruebas de Expo + `tsc --noEmit`**.

### Versión 8C · Certificados e historial académico inmutable (`T20`)

La migración `V20__course_certificates.sql` incorpora `nexora.course_certificates` con claves foráneas compuestas e `ON DELETE RESTRICT` hacia la inscripción, curso y revisión evaluada, política RLS de solo lectura para el propio alumno o un `company_admin` de su empresa (sin permisos de escritura directa para `app_runtime`) y la función `SECURITY DEFINER` `issue_course_certificate(uuid, text)` (`SET search_path = pg_catalog`, propiedad de `app_migrator`), que verifica la elegibilidad al 100 % y registra un evento durable `certificate.issued` en `nexora.audit_events`.

Ktor expone `POST /api/v1/enrollments/{enrollmentId}/certificate`, `GET /api/v1/me/certificates`, `GET /api/v1/me/certificates/{certificateId}` y `GET /api/v1/companies/{companyId}/certificates`, descritos en [OpenAPI](openapi/nexora-saas-v1.yaml).

En PostgreSQL 17.11 y Supabase Auth locales, con Flyway `V1`–`V20` validado (`validated=20`), pasaron las **181 pruebas en 43 suites del backend** (`0` fallos, `0` errores, `0` omitidas, incluyendo `CertificateRoutesUnitTest` y `CertificateIntegrationTest`) y las **27 pruebas de Expo + `tsc --noEmit`**.

### Versión 8D · Notificaciones in-app duraderas y preferencias (`T20`)

La migración `V21__notifications_and_preferences.sql` incorpora las tablas `nexora.notification_preferences` (con RLS de solo lectura/escritura propia por `user_id`) y `nexora.notifications` (solo `SELECT` propio para `app_runtime`, marcación de lectura exclusivamente vía `SECURITY DEFINER` `mark_notification_read(uuid)` y `mark_all_notifications_read()`, y generación automática mediante triggers `SECURITY DEFINER` con `search_path = pg_catalog` en `company_invitations`, `course_certificates` y comentarios de `community_items` que respetan el opt-out por usuario y omiten correos, tokens o texto moderable/privado). Quedan fuera de este alcance push externo FCM/APNs y correo SMTP.

Ktor expone `GET /api/v1/me/notifications`, `POST /api/v1/me/notifications/{notificationId}/read`, `POST /api/v1/me/notifications/read-all`, `GET /api/v1/me/notification-preferences` y `PUT /api/v1/me/notification-preferences`, descritos en [OpenAPI](openapi/nexora-saas-v1.yaml).

En PostgreSQL 17.11 y Supabase Auth locales, con Flyway `V1`–`V21` validado (`validated=21`), pasaron las **184 pruebas en 45 suites del backend** (`0` fallos, `0` errores, `0` omitidas, incluyendo `NotificationRoutesUnitTest` y `NotificationIntegrationTest`) y las **27 pruebas de Expo + `tsc --noEmit`**.

### Versión 8E · Integración cliente Expo (marca, certificados y notificaciones)

En `frontend/mobile/` se integra la Fase 8 manteniendo el aislamiento estricto de sesión (`runVerified`, descarte ante `401` o cierre de sesión y limpieza al cambiar de cuenta, `T18`/`T20`):

- **`src/catalog.ts` y `App.tsx`**: sanitización de `companyBranding` (`parseSafeCompanyBranding` / `safeAccentColor`, texto plano sin HTML ni secuencias de control, colores `#RRGGBB` validados y rutas relativas sin traversal) aplicada de forma segura en tarjetas y detalle de curso.
- **`src/certificates.ts` y `App.tsx`**: sección «Mis certificados» en «Mis cursos» y emisión/consulta del certificado inmutable al alcanzar el 100 % en `CourseLearning`.
- **`src/notifications.ts`, `src/ktor.ts` y `App.tsx`**: soporte `PUT` JSON en `createAuthorizedKtorRequest`, indicador superior con contador no leído, bandeja paginada (`markRead` / `markAllRead`) y conmutadores persistentes para `notification_preferences`.
- **Pruebas**: `test/catalog.test.mjs` ampliado junto con `test/certificates.test.mjs` y `test/notifications.test.mjs`. Se superaron **33/33 pruebas unitarias de Expo**, `tsc --noEmit` y la regresión del backend (**184/184 pruebas en 45 suites**, `0` fallos, `0` errores, `0` omitidas).

### Versión 8F · Cierre y verificación integral de Fase 8

**6 de diciembre de 2026.** Verificación integral final de la Fase 8 en la rama `ale` con PostgreSQL 17.11 y Supabase Auth GoTrue v2.197.0 locales:

- **Aislamiento de roles (`infra/local/verify-roles.sql`)**: verificación TCP autenticada superada para `app_runtime`, `app_migrator` y `app_platform`.
- **Migraciones (`V1`–`V21`)**: `Flyway validate` (`validated=21`) e `info` con las 21 migraciones en estado `Success`, confirmando `V1`–`V17` intactas y compatibilidad declarada en `HostedFlywayConfigTest`.
- **Build y regresión**: `.\gradlew.bat -p backend build "-Dnexora.test.localPostgres=true" "-Dnexora.test.localAuth=true" "-Dnexora.test.localCourses=true" --rerun-tasks` completado con **184 pruebas en 45 suites** (`0` fallos, `0` errores, `0` omitidas), junto con **33/33 pruebas unitarias de Expo** y `tsc --noEmit`.
- **Fuera de alcance declarado**: notificaciones push externas (FCM/APNs), correo SMTP, el prototipo heredado `frontend/android/` y el ensayo de restauración en entorno aislado propio de la Fase 9.

## Fase 9 · Verificación final

**6 de diciembre de 2026 · rama `esther`.** Se verificó el proyecto en Windows con JDK 21 para el backend, JDK 25 para el daemon de Android y Node.js 24 para Expo. Se usaron cuentas y cursos sintéticos en localhost.

| Comprobación | Evidencia |
| --- | --- |
| Backend e integración | `gradlew.bat -p backend build` con `-Dnexora.test.localPostgres=true`, `-Dnexora.test.localAuth=true` y `-Dnexora.test.localCourses=true` sobre PostgreSQL 17.11, Supabase Auth v2.197.0 y roles dedicados. Resultado de la regresión: 184 pruebas en 45 suites, sin fallos ni omisiones. |
| Conexión de la demo | `GET /health/ready` devolvió HTTP 200 y `checks.database=ok`. Flyway validó V1–V21 y actualizó el esquema de V17 a V21. El navegador leyó el catálogo y escribió matrícula, progreso y certificado mediante Ktor. El artefacto con las dependencias actualizadas también respondió con la base lista y devolvió los dos cursos de prueba. |
| Modo alojado en laboratorio | Se ejecutaron `prepare-roles.sql`, `bootstrap-hosted`, `link-auth-profiles.sql`, `migrate` y `validate` con `FLYWAY_MODE=hosted` y TLS `verify-full` en PostgreSQL desechable local. El historial llegó a V21 por la ruta B2 y V3–V21. |
| Restauración (T20) | `pg_dump -Fc` y `pg_restore --exit-on-error --single-transaction` sobre una base vacía creada desde `template0` en la instancia desechable. Se conservaron 2 usuarios sintéticos, 2 cursos, 1 revisión y 20 entradas versionadas exitosas. Flyway validó la base restaurada. `app_runtime`, `app_migrator` y `app_platform` se autenticaron por TCP con TLS verificado. El rol `app_runtime` recuperó los 2 cursos públicos. |
| OpenAPI (T17) | Se eliminaron las definiciones repetidas de branding, se corrigieron las apariciones del campo fuera del catálogo y se reparó el esquema de la secuencia del chat. `npm test` comprueba la validez de OpenAPI 3.0 y las referencias internas con Swagger Parser. |
| Expo web (T18 y T20) | En navegador se verificaron registro, matrícula, progreso 0–50–100 %, reapertura tras cerrar sesión, certificado emitido y aviso marcado como leído. Una segunda cuenta vio «Mis cursos» vacío. Se repitió la emisión tras corregir el contador y el aviso apareció sin abrir la bandeja. |
| Expo y Android | 34 pruebas de Expo, TypeScript, huella de Expo y exportaciones a web, Android e iOS. Se ejecutaron `:app:assembleDebug`, `:app:testDebugUnitTest`, `:app:lintDebug` y `:app:connectedDebugAndroidTest` para el prototipo en Pixel 7 con Android 17. La repetición de Windows usó un daemon nuevo y un PATH de proceso sin una comilla sobrante que impedía iniciar el ejecutor Java. Se abrió Expo Go y Metro compiló su paquete Android. |
| Dependencias | `npm audit` devolvió 0 avisos tras fijar `minimatch` 11.0.10 para `@expo/fingerprint`. Se actualizaron Jackson a 2.22.3, Logback a 1.5.34 y Guava a 33.7.2-android según la auditoría OSV del classpath de ejecución. La repetición consultó 273 coordenadas Maven de backend y Android y devolvió 0 componentes con avisos. |

Los workflows ejecutan compilación del backend, validación del contrato, exportación de Expo a las tres plataformas y lint de Android. Las pruebas que requieren la base desechable o un emulador forman parte de la comprobación local.

### Criterios de cierre pendientes

- Repetir la verificación de conexión con `app_runtime` y `app_migrator` por el Session pooler de Nexora Project (`eu-west-1`), con TLS `verify-full`, y contrastar el historial Flyway con el entorno alojado. El ensayo local cubre la ruta de migración, la restauración y la conexión TLS directa. Para la comprobación alojada se necesita acceso al proyecto y al rol de servicio.
- Repetir T18 completo cuando Expo tenga conectados los recorridos de compra, archivos o vídeo privados, comunidad y chat de la Fase 7. El recorrido de texto gratuito y los complementos disponibles ya tienen evidencia. La exportación de iOS se ejecutó en Windows y queda la ejecución en un dispositivo iOS.
- Probar archivos privados con almacenamiento y escaneo reales en el entorno de despliegue. Los resultados de integración local cubren el contrato y los adaptadores bajo el alcance de las fases 5 y 6.

## Fase 1 propuesta en cambios revisables

1. **Entorno reproducible.** Confirmar proyecto Auth de desarrollo, emisor, audiencia, tipo de clave y JWKS por canal fiable. Registrar versión PostgreSQL objetivo, red IPv4/IPv6 y modo de conexión, cuota de conexiones y coste aceptado. Preferir desarrollo local gratuito y entorno desechable compatible con Supabase. Verificar Kotlin/Ktor/JDK con una compilación aislada antes de elegir versiones.
2. **Incremento 1A · Arranque y contrato (completado, verificado el 22 de noviembre de 2026).** Se conserva `Main.kt` heredado intacto. Se ha incorporado composición Ktor `3.6.1` con Netty (`bootstrap/SaasMain.kt`, tarea Gradle `runSaas`), configuración tipada por entorno (`AppConfig`), endpoints de salud separados (`/health/live` pública mínima y `/health/ready` operativa protegible con `X-Nexora-Readiness-Token`), manejo coherente de errores HTTP con correlación `X-Request-Id` y logs sanitizados sin divulgación de mensajes sensibles (`ErrorHandling.kt`), especificación OpenAPI mínima (`docs/openapi/nexora-saas-v1.yaml`) y pruebas unitarias/HTTP verificadas junto al arranque real (`15/15` pruebas en verde; rutas de demo `/api/communities` y `/health` ausentes en el arranque SaaS). La operación protegida mínima para pruebas de identidad queda para el incremento de JWT.
3. **Incremento 1B · Identidad (implementado y verificado el 22 de noviembre de 2026).** Adaptador JWT independiente de HTTP con `nimbus-jose-jwt:10.10` (`NimbusJwtAccessTokenVerifier`), principal inmutable (`AuthenticatedPrincipal`) basado únicamente en `sub` UUID, proveedor JWKS con caché acotada, refresco coalescido con limitación de tasa, purga explícita de caché y fallo cerrado (`503`) ante indisponibilidad (`CachingJwksKeyProvider` + `HttpJwksFetcher`). Configurado por entorno (`NEXORA_AUTH_*`) con lista cerrada de algoritmos asimétricos (`ES256` por defecto, rechazando `none`/`HS*`) y exigencia de HTTPS fuera de loopback local/test. Ruta protegida mínima `GET /api/v1/auth/me` con `Cache-Control: no-store` documentada en `docs/openapi/nexora-saas-v1.yaml`. Verificado con pruebas unitarias/HTTP con claves efímeras y reloj controlable (`T01`) y prueba de integración real contra Supabase Auth local (`http://127.0.0.1:55421`, clave asimétrica `ES256` en `/.well-known/jwks.json`, `signup`, `refresh` y `logout` de `T02`). Quedan pendientes para 1C/F2 la comprobación de sesión vigente/MFA en servidor para operaciones privilegiadas y la conexión a PostgreSQL.
4. **Incremento 1C · Persistencia de infraestructura (implementado y verificado el 22 de noviembre de 2026).** Integración de `pgJDBC 42.7.14` y `HikariCP 7.1.0` con configuración tipada por entorno (`DatabaseConfig` + `AppConfig`), conexión exclusiva como `app_runtime`, `autoCommit=false`, timeouts de sentencia/bloqueo/transacción inactiva, dispatcher de E/S acotado, check `database` en `/health/ready` y cierre ordenado en parada del servidor. Unidad transaccional (`TransactionManager` + `JdbcTransactionManager`) con `SELECT set_config('app.user_id', ?, true)` parametrizado desde `AuthenticatedPrincipal` verificado, separación explícita para operaciones de infraestructura sin identidad y descarte de conexiones en estado incierto. Verificado en PostgreSQL 17 local con pool de tamaño 1 (`pg_backend_pid()` idéntico): aislamiento A/B, limpieza tras commit, rollback y excepción, rechazo de credenciales incorrectas y ausencia de privilegios DDL/SUPERUSER/BYPASSRLS (`T07`/`T08` en alcance de infraestructura).
5. **Incremento 1C · Migrador separado con Flyway (implementado y verificado el 22 de noviembre de 2026).** `Flyway 13.13.0` + `flyway-database-postgresql` con configuración independiente (`FlywayConfig` / `FLYWAY_*` solo para `app_migrator`), tarea explícita `.\gradlew.bat -p backend migrate` (`MigrateMainKt`), `cleanDisabled=true`, `baselineOnMigrate=false`, esquema `nexora` y migración inicial de infraestructura `V1__init_identity_context.sql` (`nexora.current_user_id()`, `SECURITY INVOKER`, sin tablas de negocio). El servidor Ktor no ejecuta migraciones ni recibe credenciales de migración. Las tablas de negocio (`profiles`, `companies`, `company_memberships`) y las políticas RLS reales permanecen pendientes para la Fase 2.
6. **Cierre de Fase 1 (pendiente de revisión final/CI).** Ejecutar regresión completa del backend local, build Ktor, pruebas HTTP, Supabase Auth y PostgreSQL local, revisar grants, parámetros del pool, tiempos límite y logs depurados, y añadir el job CI del backend. El aislamiento empresarial completo con RLS se acepta exclusivamente en F2.

## Entrega de Fase 0

En la entrega original los cuatro informes quedaron en el árbol local. Tras la revisión, Git permite versionar los Markdown técnicos de docs/ y docs/decisions/. Los resultados posteriores figuran en el [informe previo a Fase 1](preparacion-fase-1.md).

Migraciones aplicadas: cero. Ningún cambio en código de aplicación, configuración de producción o datos de aplicación. Los resultados y límites de ejecución de esta fase figuran en el [registro de pruebas](test-strategy.md). Siguiente entrega propuesta: fundamentos del backend, a partir del punto 1 anterior.

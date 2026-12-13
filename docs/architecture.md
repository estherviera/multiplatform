# Arquitectura de Nexora

## Estado observado
La aplicación Android, módulo `:app` en `frontend/android`, usa Compose y ViewModels. El prototipo usa Room, DataStore y Media3. La API SaaS de `backend` usa Ktor y PostgreSQL. Las compilaciones Android configuradas para formación alojada comparten esa API con Expo. El backend también incluye la API de demostración con SQLite. Consulta README.md y backend/README.md para comandos y contrato actual.

## Dirección propuesta
Evolucionar por funcionalidades, manteniendo límites claros entre presentación, reglas de negocio y datos. Conservar los puertos del backend y sus adaptadores. Introducir un cliente remoto y reconciliación de datos cuando se acuerde la integración. Definir fuente de verdad, migración y comportamiento sin conexión antes de conectar datos existentes.

La API SaaS verifica los tokens de Supabase Auth y aplica roles de empresa. Las decisiones pendientes sobre vídeo y la integración del resto del prototipo se registran en docs/decisions.

## Diagnóstico y decisiones pendientes

- NexoraRepository agrupa persistencia, sesión y archivos locales. Extraer responsabilidades gradualmente cuando una funcionalidad lo justifique y preservar sus consumidores.
- Room usa la versión de esquema 6 y dispone de rutas de actualización desde las versiones 1 a 5. Cada lección pertenece a un módulo de su curso mediante una clave foránea. Room conserva los datos del catálogo, los recursos, el progreso y los exámenes locales con sus intentos y respuestas. Se eliminó la recreación destructiva automática. La exportación de esquemas sigue pendiente.
- El acceso local calcula SHA-256 directamente para contraseñas. Diseñar autenticación de servidor y tratamiento de cuentas existentes antes de su uso real.
- El servidor ofrece comunidades locales sin autorización. Definir identidad, permisos, contratos y despliegue antes de exponerlo.
- Definir identidad y correspondencia entre Empresa local y Community, fuente de verdad y reconciliación antes de conectar cliente y servidor.
- La selección de cliente HTTP, inyección de dependencias y proveedor multimedia sigue pendiente. Evaluar requisitos, costes y alternativas mediante ADR cuando se tome cada decisión.


## Formación alojada

Android abre la formación remota por defecto. Con las propiedades de compilación del [procedimiento de despliegue](postgres-hosted.md#android-conectado-y-verificación), Android y Expo comparten identidades de Supabase Auth y consultan el mismo progreso en PostgreSQL. Room se usa en la variante de depuración que activa el prototipo local de forma explícita.

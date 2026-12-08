import { useEffect, useRef, useState, useSyncExternalStore } from 'react';
import { StatusBar } from 'expo-status-bar';
import { Ionicons } from '@expo/vector-icons';
import { LinearGradient } from 'expo-linear-gradient';
import { AuthSession, createAuthApi } from './src/auth';
import { CourseCertificate, createCertificateApi } from './src/certificates';
import { createEnrollmentApi, Enrollment, EnrollmentPage } from './src/enrollments';
import { createIdentityApi } from './src/identity';
import { completedActivityKeys, createLearningApi, LearningView, Lesson, textLessonStatus } from './src/learning';
import {
  createNotificationApi,
  InAppNotification,
  NotificationInboxPage,
  NotificationPreferences,
} from './src/notifications';
import { createSessionStore, RunVerified } from './src/session';
import { createCourseAdminApi } from './src/courseAdmin';
import { CourseAdminPanel } from './src/CourseAdminPanel';
import {
  ActivityIndicator,
  FlatList,
  Image,
  Platform,
  Pressable,
  ScrollView,
  StyleSheet,
  Text,
  TextInput,
  useWindowDimensions,
  View,
} from 'react-native';
import { SafeAreaProvider, SafeAreaView } from 'react-native-safe-area-context';
import {
  CatalogPage,
  CatalogTaxonomy,
  createCatalogApi,
  formatCoursePrice,
  MAX_OFFSET,
  PAGE_SIZE,
  PublicCourse,
  safeAccentColor,
} from './src/catalog';

const localApi = Platform.OS === 'android' ? 'http://10.0.2.2:8080' : 'http://127.0.0.1:8080';
const apiUrl = process.env.EXPO_PUBLIC_API_URL?.trim() || localApi;
const api = createCatalogApi(apiUrl);
const identity = createIdentityApi(apiUrl);
const enrollments = createEnrollmentApi(apiUrl);
const learning = createLearningApi(apiUrl);
const certificates = createCertificateApi(apiUrl);
const notificationsApi = createNotificationApi(apiUrl);
const courseAdminApi = createCourseAdminApi(apiUrl);
const localAuth = Platform.OS === 'android' ? 'http://10.0.2.2:55421' : 'http://127.0.0.1:55421';
const auth = createAuthApi(
  process.env.EXPO_PUBLIC_AUTH_URL?.trim() || (__DEV__ ? localAuth : undefined),
  process.env.EXPO_PUBLIC_SUPABASE_PUBLISHABLE_KEY?.trim(),
);
type AuthMode = 'signin' | 'signup';
type EnrollmentAccess = {
  userId?: string;
  signIn?: () => void;
  runVerified: RunVerified;
};

const colors = {
  canvas: '#F8F7FD',
  paper: '#FFFFFF',
  ink: '#171329',
  muted: '#5D5278',
  purple: '#7439EA',
  pale: '#F0EBFD',
  border: '#E6DFF1',
  hero: '#231447',
  mint: '#D8C8FF',
};

type CourseState =
  | { kind: 'loading' }
  | { kind: 'error'; message: string }
  | { kind: 'ready'; page: CatalogPage };

export default function App() {
  const [mode, setMode] = useState<AuthMode>();
  const [adminPage, setAdminPage] = useState(isAdminPage);
  const [catalogMounted, setCatalogMounted] = useState(!adminPage);
  const [session] = useState(() => createSessionStore(identity.verify, auth.signOut));
  const accountState = useSyncExternalStore(session.subscribe, session.getSnapshot);

  useEffect(() => {
    if (Platform.OS !== 'web' || typeof window === 'undefined') return;
    const updatePage = () => { setAdminPage(isAdminPage()); setMode(undefined); };
    window.addEventListener('popstate', updatePage);
    return () => window.removeEventListener('popstate', updatePage);
  }, []);

  useEffect(() => {
    if (!adminPage) setCatalogMounted(true);
  }, [adminPage]);

  function navigate(url: '/' | '/admin') {
    window.history.pushState(null, '', url);
    setAdminPage(url === '/admin');
    setMode(undefined);
  }

  const signedIn = (candidate: AuthSession) => { void session.start(candidate); setMode(undefined); };

  const account = accountState.kind === 'signedOut' ? (
    <View style={styles.accountRow}>
      {accountState.rejected && (
        <Text style={styles.muted} accessibilityLiveRegion="polite">
          La sesión no es válida. Vuelve a iniciar sesión.
        </Text>
      )}
      <Pressable accessibilityRole="button" onPress={() => setMode('signin')} style={styles.accountLink}>
        <Text style={styles.action}>Iniciar sesión</Text>
      </Pressable>
      <Action label="Registrarse" onPress={() => setMode('signup')} />
    </View>
  ) : (
    <View style={styles.accountRow}>
      {accountState.kind === 'checking' && (
        <Text style={styles.muted} accessibilityLiveRegion="polite">Verificando cuenta…</Text>
      )}
      {accountState.kind === 'unavailable' && (
        <>
          <Text style={styles.muted} accessibilityLiveRegion="polite">No se pudo verificar tu cuenta.</Text>
          <Action label="Reintentar" onPress={session.retry} />
        </>
      )}
      {accountState.kind === 'verified' && (
        <Text style={styles.muted} numberOfLines={1}>{accountState.email}</Text>
      )}
      <Pressable accessibilityRole="button" onPress={session.signOut} style={styles.accountLink}>
        <Text style={styles.action}>Cerrar sesión</Text>
      </Pressable>
    </View>
  );

  return (
    <SafeAreaProvider>
      <StatusBar style="dark" />
      <SafeAreaView style={styles.safeArea}>
        {(!adminPage || catalogMounted) && (
          <View style={adminPage || mode ? styles.hidden : styles.main}>
            <Catalog account={account} enrollmentAccess={{
              userId: accountState.kind === 'verified' ? accountState.identity.userId : undefined,
              signIn: accountState.kind === 'signedOut' ? () => setMode('signin') : undefined,
              runVerified: session.runVerified,
            }} openWebAdmin={Platform.OS === 'web' ? () => navigate('/admin') : undefined} />
          </View>
        )}
        {adminPage && (accountState.kind === 'signedOut' ? (
          <AuthForm admin mode={mode ?? 'signin'} onChangeMode={setMode} onBack={() => navigate('/')} onSignedIn={signedIn}
            rejected={accountState.rejected} />
        ) : (
          <View style={styles.main}>
            <View style={styles.topbar}>
              <Text style={styles.brand}>Nexora</Text>
              <Action label="Volver al catálogo" onPress={() => navigate('/')} />
              {account}
            </View>
            {accountState.kind === 'verified' && <CourseAdminPanel key={accountState.identity.userId} api={courseAdminApi}
              auth={auth} getTaxonomy={api.taxonomy} runVerified={session.runVerified} />}
          </View>
        ))}
        {!adminPage && mode && <AuthForm mode={mode} onChangeMode={setMode} onBack={() => setMode(undefined)} onSignedIn={signedIn} />}
      </SafeAreaView>
    </SafeAreaProvider>
  );
}

function isAdminPage() {
  return Platform.OS === 'web' && typeof window !== 'undefined' && /^\/admin\/?$/.test(window.location.pathname);
}

const sidebarLinks = [
  { label: 'Inicio', icon: 'home-outline', view: 'explore' },
  { label: 'Explorar cursos', icon: 'layers-outline', view: 'explore' },
  { label: 'Mis cursos', icon: 'school-outline', view: 'enrolled' },
  { label: 'Administrar cursos', icon: 'settings-outline', view: 'admin' },
  { label: 'Comunidad', icon: 'people-outline' },
  { label: 'Mensajes', icon: 'chatbubble-ellipses-outline' },
  { label: 'Calendario', icon: 'calendar-outline' },
  { label: 'Favoritos', icon: 'heart-outline', view: 'favorites' },
] as const;

type CatalogView = 'explore' | 'favorites' | 'enrolled' | 'notifications' | 'admin';
const catalogArt = require('./assets/catalog-art-reference.png');

function ReferenceArt({ region, width, height }: {
  region: { x: number; y: number; width: number; height: number };
  width: number;
  height: number;
}) {
  const scale = Math.max(width / region.width, height / region.height);
  return (
    <View pointerEvents="none" style={{ width, height, overflow: 'hidden' }}>
      <Image source={catalogArt} resizeMode="stretch" accessible={false} style={{
        position: 'absolute', width: 1240 * scale, height: 1269 * scale,
        left: (width - region.width * scale) / 2 - region.x * scale,
        top: (height - region.height * scale) / 2 - region.y * scale,
      }} />
    </View>
  );
}

function Sidebar({ view, onChange, signedIn }: { view: CatalogView; onChange: (view: CatalogView) => void; signedIn: boolean }) {
  return (
    <LinearGradient colors={['#17112F', '#1B1438', '#291960']} style={styles.sidebar}>
      <View style={styles.sidebarArtwork}>
        <ReferenceArt region={{ x: 0, y: 545, width: 228, height: 245 }} width={228} height={245} />
      </View>
      <View style={styles.sidebarBrand}>
        <View style={styles.mark}><Text style={styles.markText}>N</Text></View>
        <Text style={styles.sidebarName}>Nexora</Text>
      </View>
      <View style={styles.sidebarLinks}>
        {sidebarLinks.filter(link => signedIn || !('view' in link && link.view === 'admin')).map(link => {
          const destination = 'view' in link ? link.view : undefined;
          const current = link.label !== 'Inicio' && destination === view;
          return (
            <Pressable key={link.label} accessibilityRole="button"
              accessibilityState={{ selected: current, disabled: !destination }} disabled={!destination}
              onPress={() => destination && onChange(destination)}
              style={[styles.sidebarLink, current && styles.sidebarActive]}>
              <Ionicons name={link.icon} size={22} color={colors.paper} />
              <Text style={styles.sidebarLabel}>{link.label}</Text>
            </Pressable>
          );
        })}
      </View>
    </LinearGradient>
  );
}

function SearchField({ search, onChange, top = false }: {
  search: string; onChange: (value: string) => void; top?: boolean;
}) {
  return (
    <View style={[styles.searchBox, top && styles.topSearch]}>
      <Ionicons name="search-outline" size={21} color={colors.muted} />
      <TextInput style={styles.search} accessibilityLabel="Buscar por curso o academia en esta página"
        placeholder="Buscar curso o academia…" placeholderTextColor={colors.muted}
        value={search} onChangeText={onChange} returnKeyType="search" />
    </View>
  );
}

function Catalog({ account, enrollmentAccess, openWebAdmin }: {
  account: React.ReactNode; enrollmentAccess: EnrollmentAccess; openWebAdmin?: () => void;
}) {
  const { width } = useWindowDimensions();
  const desktop = width >= 890;
  const contentWidth = Math.min(width - (desktop ? 228 : 0), 1240);
  const columns = contentWidth >= 900 ? 3 : contentWidth >= 620 ? 2 : 1;
  const cardWidth = (contentWidth - 48 - (columns - 1) * 16) / columns;
  const [view, setView] = useState<CatalogView>('explore');
  const [favorites, setFavorites] = useState<Record<string, PublicCourse>>({});
  const changeView = (destination: CatalogView) => {
    if (destination === 'admin' && openWebAdmin) { openWebAdmin(); return; }
    setSelected(undefined);
    setView(destination);
    list.current?.scrollToOffset({ offset: 0, animated: false });
  };
  const toggleFavorite = (course: PublicCourse) => {
    setFavorites(current => {
      const updated = { ...current };
      if (updated[course.id]) delete updated[course.id];
      else updated[course.id] = course;
      return updated;
    });
  };
  const [search, setSearch] = useState('');
  const [selected, setSelected] = useState<PublicCourse>();
  const [catalog, setCatalog] = useState<CourseState>({ kind: 'loading' });
  const [taxonomy, setTaxonomy] = useState<CatalogTaxonomy>();
  const [taxonomyFailed, setTaxonomyFailed] = useState(false);
  const [categoryId, setCategoryId] = useState<string>();
  const [topicId, setTopicId] = useState<string>();
  const [offset, setOffset] = useState(0);
  const [unreadNotifications, setUnreadNotifications] = useState(0);
  const [notificationRefresh, setNotificationRefresh] = useState(0);
  const list = useRef<FlatList<PublicCourse>>(null);
  const goToPage = (newOffset: number) => {
    list.current?.scrollToOffset({ offset: 0, animated: false });
    setOffset(newOffset);
  };
  const [refresh, setRefresh] = useState(0);

  useEffect(() => {
    const controller = new AbortController();
    setTaxonomyFailed(false);
    api.taxonomy(controller.signal).then(result => {
      if (!controller.signal.aborted) setTaxonomy(result);
    }).catch(() => {
      if (!controller.signal.aborted) setTaxonomyFailed(true);
    });
    return () => controller.abort();
  }, [refresh]);

  useEffect(() => {
    const controller = new AbortController();
    setCatalog({ kind: 'loading' });
    api.courses({ categoryId, topicId, offset }, controller.signal).then(page => {
      if (!controller.signal.aborted) setCatalog({ kind: 'ready', page });
    }).catch(error => {
      if (controller.signal.aborted) return;
      const message = error instanceof Error && error.name === 'Error'
        ? error.message
        : 'Comprueba que Ktor está en marcha y que el móvil puede acceder a su dirección.';
      setCatalog({ kind: 'error', message });
    });
    return () => controller.abort();
  }, [categoryId, topicId, offset, refresh]);

  useEffect(() => {
    if (!enrollmentAccess.userId) {
      setUnreadNotifications(0);
      return;
    }
    let active = true;
    enrollmentAccess.runVerified((token, signal) => notificationsApi.list(0, true, token, signal)).then(result => {
      if (active && result) setUnreadNotifications(result.unreadCount);
    }).catch(() => {
      if (active) setUnreadNotifications(0);
    });
    return () => { active = false; };
  }, [enrollmentAccess.userId, enrollmentAccess.runVerified, notificationRefresh]);

  const page = catalog.kind === 'ready' ? catalog.page : undefined;
  const categoryNames = new Map(taxonomy?.categories.map(({ id, label }) => [id, label]));
  const query = search.trim().toLocaleLowerCase('es');
  const visibleCourses = (view === 'favorites' ? Object.values(favorites) : page?.items ?? []).filter(item =>
    !query || [item.title, item.companyName, item.companyBranding?.displayName ?? '']
      .some(value => value.toLocaleLowerCase('es').includes(query)),
  );
  const filtered = Boolean(categoryId || topicId || query);
  const clearFilters = () => {
    setSearch('');
    setCategoryId(undefined);
    setTopicId(undefined);
    setOffset(0);
  };

  if (selected) {
    return <CourseDetail course={selected} category={categoryNames.get(selected.categoryId ?? '')}
      onBack={() => setSelected(undefined)} account={account} enrollmentAction={selected.priceMinor === 0 && (
        enrollmentAccess.userId
          ? <EnrollButton key={enrollmentAccess.userId} courseId={selected.id} runVerified={enrollmentAccess.runVerified}
              onViewCourses={() => changeView('enrolled')} />
          : enrollmentAccess.signIn && <Action label="Inicia sesión para matricularte" onPress={enrollmentAccess.signIn} />
      )} />;
  }

  return (
    <View style={styles.dashboard}>
      {desktop && <Sidebar view={view} onChange={changeView} signedIn={Boolean(enrollmentAccess.userId)} />}
      <View style={styles.main}>
        <View style={styles.topbar}>
          {desktop && (view === 'explore' || view === 'favorites') ? <SearchField search={search} onChange={setSearch} top /> : (
            <View style={styles.mobileBrand}>
              <View style={styles.mark}><Text style={styles.markText}>N</Text></View>
              <Text style={styles.brand}>Nexora</Text>
            </View>
          )}
          {(view === 'explore' || view === 'favorites') && <Pressable accessibilityRole="button" accessibilityLabel="Actualizar catálogo"
            onPress={() => setRefresh(previous => previous + 1)} style={styles.iconButton}>
            <Ionicons name="refresh-outline" size={22} color={colors.muted} />
          </Pressable>}
          {!desktop && <Pressable accessibilityRole="button"
            accessibilityLabel={view === 'enrolled' ? 'Explorar cursos' : 'Mis cursos'}
            onPress={() => changeView(view === 'enrolled' ? 'explore' : 'enrolled')} style={styles.iconButton}>
            <Ionicons name={view === 'enrolled' ? 'layers-outline' : 'school-outline'} size={22} color={colors.purple} />
          </Pressable>}
          {!desktop && enrollmentAccess.userId && <Pressable accessibilityRole="button" accessibilityLabel="Administrar cursos"
            accessibilityState={{ selected: view === 'admin' }} onPress={() => changeView('admin')} style={styles.iconButton}>
            <Ionicons name="settings-outline" size={22} color={colors.purple} />
          </Pressable>}
          <Pressable accessibilityRole="button" accessibilityLabel="Favoritos" accessibilityState={{ selected: view === 'favorites' }}
            onPress={() => changeView(view === 'favorites' ? 'explore' : 'favorites')} style={styles.iconButton}>
            <Ionicons name={view === 'favorites' ? 'heart' : 'heart-outline'} size={22} color={colors.purple} />
          </Pressable>
          {enrollmentAccess.userId && (
            <Pressable
              accessibilityRole="button"
              accessibilityLabel={`Notificaciones (${unreadNotifications} sin leer)`}
              accessibilityState={{ selected: view === 'notifications' }}
              onPress={() => changeView(view === 'notifications' ? 'explore' : 'notifications')}
              style={styles.iconButton}
            >
              <Ionicons
                name={view === 'notifications' ? 'notifications' : 'notifications-outline'}
                size={22}
                color={colors.purple}
              />
              {unreadNotifications > 0 && (
                <View style={styles.unreadBadge}>
                  <Text style={styles.unreadBadgeText}>{unreadNotifications > 99 ? '99+' : unreadNotifications}</Text>
                </View>
              )}
            </Pressable>
          )}
          {account}
        </View>
    {view === 'admin' ? (
      enrollmentAccess.userId
        ? <CourseAdminPanel key={enrollmentAccess.userId} api={courseAdminApi} auth={auth} getTaxonomy={api.taxonomy}
            runVerified={enrollmentAccess.runVerified} />
        : <View style={[styles.layout, styles.header]}>
            <Text style={styles.sectionTitle} accessibilityRole="header">Administración de cursos</Text>
            {enrollmentAccess.signIn && <Action label="Inicia sesión" onPress={enrollmentAccess.signIn} />}
          </View>
    ) : view === 'notifications' ? (
      enrollmentAccess.userId
        ? <NotificationsPanel key={enrollmentAccess.userId} runVerified={enrollmentAccess.runVerified}
            onUnreadChange={setUnreadNotifications} />
        : <View style={[styles.layout, styles.header]}>
            <Text style={styles.sectionTitle} accessibilityRole="header">Notificaciones</Text>
            {enrollmentAccess.signIn && <Action label="Inicia sesión para ver tus notificaciones" onPress={enrollmentAccess.signIn} />}
          </View>
    ) : view === 'enrolled' ? (
      enrollmentAccess.userId
        ? <MyCourses key={enrollmentAccess.userId} runVerified={enrollmentAccess.runVerified}
            onCertificateIssued={() => setNotificationRefresh(current => current + 1)} />
        : <View style={[styles.layout, styles.header]}>
            <Text style={styles.sectionTitle} accessibilityRole="header">Mis cursos</Text>
            {enrollmentAccess.signIn && <Action label="Inicia sesión para ver tus cursos" onPress={enrollmentAccess.signIn} />}
          </View>
    ) : <FlatList
      key={columns}
      ref={list}
      numColumns={columns}
      columnWrapperStyle={columns > 1 ? styles.cardRow : undefined}
      style={styles.list}
      contentContainerStyle={styles.layout}
      data={visibleCourses}
      keyExtractor={course => course.id}
      renderItem={({ item }) => (
        <CourseCard course={item} category={categoryNames.get(item.categoryId ?? '')} width={cardWidth}
          onPress={() => setSelected(item)} favorite={Boolean(favorites[item.id])} onFavorite={() => toggleFavorite(item)} />
      )}
      ListHeaderComponent={
        <View style={styles.header}>
          {view === 'explore' ? (
            <LinearGradient colors={['#20123E', '#4920B0', '#A666F0']} start={{ x: 0, y: 0.3 }} end={{ x: 1, y: 0.7 }}
              style={styles.catalogHero}>
              {contentWidth >= 630 && <View style={styles.heroArtwork}>
                <ReferenceArt region={{ x: 832, y: 103, width: 392, height: 250 }} width={Math.min(385, contentWidth * 0.39)} height={240} />
              </View>}
              <View style={[styles.heroContent, contentWidth >= 630 && styles.heroContentWide]}>
                <Text style={styles.title} accessibilityRole="header">Explorar <Text style={styles.accentTitle}>cursos</Text></Text>
                <Text style={styles.intro}>Encuentra formación por categoría y temática.</Text>
                <SearchField search={search} onChange={setSearch} />
              </View>
            </LinearGradient>
          ) : <Text style={styles.sectionTitle} accessibilityRole="header">Favoritos</Text>}
          {view === 'explore' && taxonomy && (
            <View style={styles.filters}>
              <FilterRow label="Categoría" options={taxonomy.categories} value={categoryId}
                onChange={value => { setOffset(0); setCategoryId(value); }} />
              <FilterRow label="Temática" options={taxonomy.topics} value={topicId}
                onChange={value => { setOffset(0); setTopicId(value); }} />
            </View>
          )}
          {view === 'explore' && taxonomyFailed && !taxonomy && <Text style={styles.muted}>Filtros temporalmente no disponibles.</Text>}
          {view === 'explore' && <View style={styles.section}>
            <Ionicons name="flame" size={25} color="#F25F43" />
            <Text style={styles.sectionTitle} accessibilityRole="header">Cursos destacados</Text>
            {filtered && <Pressable accessibilityRole="button" onPress={clearFilters}>
              <Text style={styles.action}>Ver todos →</Text>
            </Pressable>}
          </View>}
        </View>
      }
      ListEmptyComponent={
        view === 'favorites' ? (
          <View style={styles.panel}>
            <Text style={styles.panelTitle}>{query ? 'Sin resultados' : 'Aún no tienes favoritos'}</Text>
            <Text style={styles.muted}>{query ? 'Prueba con otro término.' : 'Guarda un curso con el corazón para encontrarlo aquí.'}</Text>
          </View>
        ) : catalog.kind === 'loading' ? (
          <View style={styles.panel} accessible accessibilityRole="progressbar">
            <ActivityIndicator color={colors.purple} />
            <Text style={styles.muted}>Cargando cursos…</Text>
          </View>
        ) : catalog.kind === 'error' ? (
          <View style={styles.panel} accessibilityLiveRegion="polite">
            <Text style={styles.panelTitle}>No se pudo cargar el catálogo</Text>
            <Text style={styles.muted}>{catalog.message}</Text>
            <Action label="Reintentar" onPress={() => setRefresh(previous => previous + 1)} />
          </View>
        ) : (
          <View style={styles.panel} accessibilityLiveRegion="polite">
            <Text style={styles.panelTitle}>{filtered ? 'Sin resultados' : 'Aún no hay cursos'}</Text>
            <Text style={styles.muted}>
              {filtered ? 'Prueba con otros filtros.' : 'Aquí aparecerán los cursos públicos publicados.'}
            </Text>
            {filtered && <Action label="Quitar filtros" onPress={clearFilters} />}
          </View>
        )
      }
      ListFooterComponent={view === 'explore' && page && (page.hasMore || offset > 0) ? (
        <View style={styles.pagination}>
          {offset > 0 && <Action label="Anterior" onPress={() => goToPage(Math.max(0, offset - PAGE_SIZE))} />}
          {page.hasMore && offset + PAGE_SIZE <= MAX_OFFSET &&
            <Action label="Siguiente" onPress={() => goToPage(offset + PAGE_SIZE)} />}
        </View>
      ) : undefined}
    />}
      </View>
    </View>
  );
}

function MyCourses({ runVerified, onCertificateIssued }: {
  runVerified: RunVerified;
  onCertificateIssued: () => void;
}) {
  const [offset, setOffset] = useState(0);
  const [refresh, setRefresh] = useState(0);
  const [page, setPage] = useState<EnrollmentPage>();
  const [failed, setFailed] = useState(false);
  const [myCertificates, setMyCertificates] = useState<CourseCertificate[]>([]);
  const [certLoadFailed, setCertLoadFailed] = useState(false);
  const [selected, setSelected] = useState<Enrollment>();

  useEffect(() => {
    let active = true;
    setPage(undefined);
    setFailed(false);
    runVerified((token, signal) => enrollments.list(offset, token, signal)).then(result => {
      if (active && result) setPage(result);
    }).catch(() => {
      if (active) setFailed(true);
    });
    return () => { active = false; };
  }, [offset, refresh, runVerified]);

  useEffect(() => {
    let active = true;
    setCertLoadFailed(false);
    runVerified((token, signal) => certificates.list(0, token, signal)).then(result => {
      if (active && result) setMyCertificates(result.items);
    }).catch(() => {
      if (active) setCertLoadFailed(true);
    });
    return () => { active = false; };
  }, [refresh, runVerified]);

  if (selected) {
    const existingCertificate = myCertificates.find(item => item.enrollmentId === selected.id);
    return <CourseLearning key={selected.courseId} course={selected} existingCertificate={existingCertificate}
      onCertificateIssued={issued => {
        setMyCertificates(current => current.some(item => item.id === issued.id) ? current : [issued, ...current]);
        onCertificateIssued();
      }}
      runVerified={runVerified} onBack={() => setSelected(undefined)} />;
  }

  return (
    <ScrollView contentContainerStyle={[styles.layout, styles.header]}>
      <Text style={styles.sectionTitle} accessibilityRole="header">Mis cursos</Text>
      {failed ? (
        <View style={styles.panel} accessibilityLiveRegion="polite">
          <Text style={styles.muted}>No se pudieron cargar tus cursos.</Text>
          <Action label="Reintentar" onPress={() => setRefresh(previous => previous + 1)} />
        </View>
      ) : !page ? (
        <View style={styles.panel} accessible accessibilityRole="progressbar">
          <ActivityIndicator color={colors.purple} />
          <Text style={styles.muted}>Cargando tus cursos…</Text>
        </View>
      ) : (
        <>
          {page.items.length === 0 && (
            <Text style={styles.muted}>{offset === 0 ? 'Aún no tienes matrículas.' : 'No hay matrículas en esta página.'}</Text>
          )}
          {page.items.map(item => {
            const issued = myCertificates.find(cert => cert.enrollmentId === item.id);
            return (
              <Pressable style={styles.detailPanel} key={item.id} accessibilityRole="button"
                onPress={() => setSelected(item)}>
                <Text style={styles.panelTitle}>{item.courseTitle ?? 'Curso con título no disponible'}</Text>
                {issued && <Text style={styles.brandTagline}>Certificado emitido · {issued.certificateNumber}</Text>}
              </Pressable>
            );
          })}
          {(offset > 0 || page.hasMore) && <View style={styles.pagination}>
            {offset > 0 && <Action label="Anterior" onPress={() => setOffset(Math.max(0, offset - page.limit))} />}
            {page.hasMore && offset + page.limit <= MAX_OFFSET &&
              <Action label="Siguiente" onPress={() => setOffset(offset + page.limit)} />}
          </View>}
        </>
      )}
      <Text style={styles.sectionTitle} accessibilityRole="header">Mis certificados</Text>
      {certLoadFailed ? (
        <Text style={styles.muted}>No se pudieron cargar tus certificados ahora.</Text>
      ) : myCertificates.length === 0 ? (
        <Text style={styles.muted}>Cuando completes el 100 % de un curso podrás emitir su certificado aquí.</Text>
      ) : (
        myCertificates.map(cert => <CertificateSummaryCard key={cert.id} certificate={cert} />)
      )}
    </ScrollView>
  );
}

function CertificateSummaryCard({ certificate }: { certificate: CourseCertificate }) {
  return (
    <View style={styles.detailPanel}>
      <Text style={styles.brandTagline}>{certificate.certificateNumber}</Text>
      <Text style={styles.panelTitle}>{certificate.courseTitle}</Text>
      <Text style={styles.muted}>
        {certificate.companyName} · Titular: {certificate.learnerName} · Revisión #{certificate.revisionNumber}
      </Text>
      <Text style={styles.muted}>
        Lecciones: {certificate.completedLessons}/{certificate.totalLessons}
        {certificate.averageExerciseScorePercent != null ? ` · Nota media: ${certificate.averageExerciseScorePercent}%` : ''}
        {` · Emitido: ${formatShortDate(certificate.issuedAt)}`}
      </Text>
    </View>
  );
}

function NotificationsPanel({ runVerified, onUnreadChange }: {
  runVerified: RunVerified;
  onUnreadChange: (count: number) => void;
}) {
  const [offset, setOffset] = useState(0);
  const [unreadOnly, setUnreadOnly] = useState(false);
  const [refresh, setRefresh] = useState(0);
  const [inbox, setInbox] = useState<NotificationInboxPage>();
  const [inboxError, setInboxError] = useState('');
  const [actionBusyId, setActionBusyId] = useState<string>();
  const [markAllBusy, setMarkAllBusy] = useState(false);
  const [preferences, setPreferences] = useState<NotificationPreferences>();
  const [prefError, setPrefError] = useState('');
  const [prefSaved, setPrefSaved] = useState('');
  const [savingPrefs, setSavingPrefs] = useState(false);

  useEffect(() => {
    let active = true;
    setInboxError('');
    runVerified((token, signal) => notificationsApi.list(offset, unreadOnly, token, signal)).then(result => {
      if (active && result) {
        setInbox(result);
        onUnreadChange(result.unreadCount);
      }
    }).catch(error => {
      if (active) setInboxError(learningError(error, 'No se pudieron cargar tus notificaciones.'));
    });
    return () => { active = false; };
  }, [offset, unreadOnly, refresh, runVerified, onUnreadChange]);

  useEffect(() => {
    let active = true;
    setPrefError('');
    runVerified((token, signal) => notificationsApi.getPreferences(token, signal)).then(result => {
      if (active && result) setPreferences(result);
    }).catch(error => {
      if (active) setPrefError(learningError(error, 'No se pudieron cargar las preferencias.'));
    });
    return () => { active = false; };
  }, [refresh, runVerified]);

  async function markRead(notificationId: string) {
    if (actionBusyId) return;
    setActionBusyId(notificationId);
    setInboxError('');
    try {
      const updated = await runVerified((token, signal) => notificationsApi.markRead(notificationId, token, signal));
      if (updated) {
        setRefresh(previous => previous + 1);
      }
    } catch (error) {
      setInboxError(learningError(error, 'No se pudo marcar la notificación como leída.'));
    } finally {
      setActionBusyId(undefined);
    }
  }

  async function markAllRead() {
    if (markAllBusy) return;
    setMarkAllBusy(true);
    setInboxError('');
    try {
      const result = await runVerified((token, signal) => notificationsApi.markAllRead(token, signal));
      if (result) {
        onUnreadChange(result.unreadCount);
        setOffset(0);
        setRefresh(previous => previous + 1);
      }
    } catch (error) {
      setInboxError(learningError(error, 'No se pudieron marcar las notificaciones como leídas.'));
    } finally {
      setMarkAllBusy(false);
    }
  }

  async function togglePreference(
    field: 'inAppEnabled' | 'invitationEventsEnabled' | 'certificateEventsEnabled' | 'communityEventsEnabled',
  ) {
    if (!preferences || savingPrefs) return;
    const next = { ...preferences, [field]: !preferences[field] };
    setSavingPrefs(true);
    setPrefError('');
    setPrefSaved('');
    try {
      const updated = await runVerified((token, signal) => notificationsApi.updatePreferences({
        inAppEnabled: next.inAppEnabled,
        invitationEventsEnabled: next.invitationEventsEnabled,
        certificateEventsEnabled: next.certificateEventsEnabled,
        communityEventsEnabled: next.communityEventsEnabled,
      }, token, signal));
      if (updated) {
        setPreferences(updated);
        setPrefSaved('Preferencias actualizadas.');
      }
    } catch (error) {
      setPrefError(learningError(error, 'No se pudieron guardar tus preferencias.'));
    } finally {
      setSavingPrefs(false);
    }
  }

  return (
    <ScrollView contentContainerStyle={[styles.layout, styles.header]}>
      <View style={styles.detailTop}>
        <Text style={styles.sectionTitle} accessibilityRole="header">
          Notificaciones {inbox ? `(${inbox.unreadCount} sin leer)` : ''}
        </Text>
        <Action label="Actualizar" onPress={() => setRefresh(previous => previous + 1)} />
      </View>

      <View style={styles.chips}>
        <Pressable accessibilityRole="button" accessibilityState={{ selected: !unreadOnly }}
          style={[styles.chip, !unreadOnly && styles.selectedChip]}
          onPress={() => { setOffset(0); setUnreadOnly(false); }}>
          <Text style={[styles.chipText, !unreadOnly && styles.selectedChipText]}>Todas</Text>
        </Pressable>
        <Pressable accessibilityRole="button" accessibilityState={{ selected: unreadOnly }}
          style={[styles.chip, unreadOnly && styles.selectedChip]}
          onPress={() => { setOffset(0); setUnreadOnly(true); }}>
          <Text style={[styles.chipText, unreadOnly && styles.selectedChipText]}>Solo no leídas</Text>
        </Pressable>
        {inbox && inbox.unreadCount > 0 && (
          <Action label={markAllBusy ? 'Marcando…' : 'Marcar todas como leídas'} disabled={markAllBusy} onPress={markAllRead} />
        )}
      </View>

      {inboxError !== '' && (
        <View style={styles.panel} accessibilityLiveRegion="polite">
          <Text style={styles.muted}>{inboxError}</Text>
          <Action label="Reintentar" onPress={() => setRefresh(previous => previous + 1)} />
        </View>
      )}

      {!inbox && inboxError === '' ? (
        <View style={styles.panel} accessible accessibilityRole="progressbar">
          <ActivityIndicator color={colors.purple} />
          <Text style={styles.muted}>Cargando notificaciones…</Text>
        </View>
      ) : inbox && inbox.items.length === 0 ? (
        <View style={styles.panel}>
          <Text style={styles.muted}>
            {unreadOnly ? 'No tienes notificaciones pendientes sin leer.' : 'Aún no tienes notificaciones.'}
          </Text>
        </View>
      ) : inbox && (
        <>
          {inbox.items.map((item: InAppNotification) => (
            <View key={item.id} style={styles.detailPanel}>
              <Text style={styles.brandTagline}>
                {item.readAt ? `Leída · ${formatShortDate(item.createdAt)}` : `Sin leer · ${formatShortDate(item.createdAt)}`}
              </Text>
              <Text style={styles.panelTitle}>{item.title}</Text>
              <Text style={styles.muted}>{item.body}</Text>
              {!item.readAt && (
                <Action label={actionBusyId === item.id ? 'Marcando…' : 'Marcar leída'}
                  disabled={actionBusyId === item.id} onPress={() => markRead(item.id)} />
              )}
            </View>
          ))}
          {(offset > 0 || inbox.hasMore) && (
            <View style={styles.pagination}>
              {offset > 0 && <Action label="Anterior" onPress={() => setOffset(Math.max(0, offset - inbox.limit))} />}
              {inbox.hasMore && offset + inbox.limit <= MAX_OFFSET &&
                <Action label="Siguiente" onPress={() => setOffset(offset + inbox.limit)} />}
            </View>
          )}
        </>
      )}

      <View style={styles.detailPanel}>
        <Text style={styles.panelTitle} accessibilityRole="header">Preferencias de notificaciones</Text>
        {prefError !== '' && <Text style={styles.muted} accessibilityLiveRegion="polite">{prefError}</Text>}
        {prefSaved !== '' && <Text style={styles.brandTagline} accessibilityLiveRegion="polite">{prefSaved}</Text>}
        {preferences ? (
          <>
            <PreferenceRow label="Notificaciones in-app habilitadas" value={preferences.inAppEnabled}
              disabled={savingPrefs} onToggle={() => togglePreference('inAppEnabled')} />
            <PreferenceRow label="Invitaciones a empresas" value={preferences.invitationEventsEnabled}
              disabled={savingPrefs} onToggle={() => togglePreference('invitationEventsEnabled')} />
            <PreferenceRow label="Certificados emitidos" value={preferences.certificateEventsEnabled}
              disabled={savingPrefs} onToggle={() => togglePreference('certificateEventsEnabled')} />
            <PreferenceRow label="Comentarios en comunidad" value={preferences.communityEventsEnabled}
              disabled={savingPrefs} onToggle={() => togglePreference('communityEventsEnabled')} />
          </>
        ) : (
          <Text style={styles.muted}>Cargando preferencias…</Text>
        )}
      </View>
    </ScrollView>
  );
}

function PreferenceRow({ label, value, disabled, onToggle }: {
  label: string; value: boolean; disabled: boolean; onToggle: () => void;
}) {
  return (
    <Pressable accessibilityRole="switch" accessibilityLabel={label} accessibilityState={{ checked: value, disabled }}
      disabled={disabled} onPress={onToggle} style={[styles.chip, value && styles.selectedChip]}>
      <Ionicons name={value ? 'checkmark-circle' : 'ellipse-outline'} size={18} color={value ? colors.paper : colors.muted} />
      <Text style={[styles.chipText, value && styles.selectedChipText]}>{label}: {value ? 'Sí' : 'No'}</Text>
    </Pressable>
  );
}

function formatShortDate(iso: string): string {
  const date = new Date(iso);
  return Number.isNaN(date.getTime()) ? iso : date.toLocaleDateString('es-ES');
}

function CourseLearning({ course, existingCertificate, onCertificateIssued, runVerified, onBack }: {
  course: Enrollment;
  existingCertificate?: CourseCertificate;
  onCertificateIssued: (certificate: CourseCertificate) => void;
  runVerified: RunVerified;
  onBack: () => void;
}) {
  const [view, setView] = useState<LearningView>();
  const [loadError, setLoadError] = useState('');
  const [refresh, setRefresh] = useState(0);
  const [selected, setSelected] = useState<Lesson>();
  const [saveError, setSaveError] = useState('');
  const [saving, setSaving] = useState(false);
  const [issuedCert, setIssuedCert] = useState<CourseCertificate | undefined>(existingCertificate);
  const [issuingCert, setIssuingCert] = useState(false);
  const [certError, setCertError] = useState('');
  const savePending = useRef(false);

  useEffect(() => {
    if (existingCertificate) setIssuedCert(existingCertificate);
  }, [existingCertificate]);

  useEffect(() => {
    let active = true;
    runVerified((token, signal) => learning.open(course.courseId, token, signal)).then(result => {
      if (active && result) setView(result);
    }).catch(error => {
      if (active) setLoadError(learningError(error, 'No se pudo cargar el temario.'));
    });
    return () => { active = false; };
  }, [course.courseId, refresh, runVerified]);

  function reload() {
    setView(undefined);
    setSelected(undefined);
    setLoadError('');
    setSaveError('');
    setRefresh(previous => previous + 1);
  }

  async function complete(lesson: Lesson, revisionId: string) {
    if (savePending.current) return;
    savePending.current = true;
    setSaving(true);
    setSaveError('');
    try {
      const progress = await runVerified((token, signal) =>
        learning.complete(course.courseId, revisionId, lesson.id, token, signal));
      if (progress) setView(current => current?.revision.id === revisionId ? { ...current, progress } : current);
    } catch (error) {
      setSaveError(learningError(error, 'No se pudo guardar el progreso.'));
    } finally {
      savePending.current = false;
      setSaving(false);
    }
  }

  async function requestCertificate() {
    if (issuingCert) return;
    setIssuingCert(true);
    setCertError('');
    try {
      const issued = await runVerified((token, signal) => certificates.issue(course.id, token, signal));
      if (issued) {
        setIssuedCert(issued);
        onCertificateIssued(issued);
      }
    } catch (error) {
      setCertError(learningError(error, 'No se pudo emitir el certificado.'));
    } finally {
      setIssuingCert(false);
    }
  }

  const completed = view ? completedActivityKeys(view) : new Set<string>();

  return (
    <ScrollView contentContainerStyle={[styles.layout, styles.header]}>
      <View style={styles.detailTop}>
        <Text style={styles.sectionTitle} accessibilityRole="header">{course.courseTitle ?? 'Temario del curso'}</Text>
        <Action label="Volver a Mis cursos" onPress={onBack} />
      </View>
      {loadError ? (
        <View style={styles.panel} accessibilityLiveRegion="polite">
          <Text style={styles.muted}>{loadError}</Text>
          <Action label="Reintentar" onPress={reload} />
        </View>
      ) : !view ? (
        <View style={styles.panel} accessible accessibilityRole="progressbar">
          <ActivityIndicator color={colors.purple} />
          <Text style={styles.muted}>Cargando temario…</Text>
        </View>
      ) : (
        <>
          <Text style={styles.panelTitle} accessibilityLiveRegion="polite">
            {view.progress.percent} % completado ({view.progress.completedLessons} de {view.progress.totalLessons} lecciones)
          </Text>
          {issuedCert ? (
            <CertificateSummaryCard certificate={issuedCert} />
          ) : view.progress.percent === 100 && (
            <View style={styles.detailPanel}>
              <Text style={styles.panelTitle}>Curso completado al 100 %</Text>
              {certError !== '' && <Text style={styles.muted} accessibilityLiveRegion="polite">{certError}</Text>}
              <Action label={issuingCert ? 'Emitiendo certificado…' : 'Emitir certificado'}
                disabled={issuingCert} onPress={requestCertificate} />
            </View>
          )}
          {!view.canProgress && <Text style={styles.muted}>Curso de solo lectura.</Text>}
          {view.revision.modules.map(module => (
            <View key={module.id} style={styles.detailPanel}>
              <Text style={styles.panelTitle} accessibilityRole="header">{module.title}</Text>
              {module.lessons.map(lesson => {
                const status = textLessonStatus(lesson, completed, view.canProgress);
                const isOpen = selected?.id === lesson.id;
                return (
                  <View key={lesson.id} style={styles.lesson}>
                    {status === 'locked' || status === 'exercise' ? (
                      <>
                        <Text style={styles.panelTitle}>{lesson.title}</Text>
                        <Text style={styles.muted}>
                          {status === 'locked' ? 'Completa primero la lección requerida.' :
                            completed.has(lesson.activityKey) ? 'Ejercicio completado.' : 'Ejercicio pendiente.'}
                        </Text>
                      </>
                    ) : (
                      <Pressable accessibilityRole="button" accessibilityState={{ expanded: isOpen }} disabled={saving}
                        onPress={() => { setSelected(isOpen ? undefined : lesson); setSaveError(''); }}>
                        <Text style={styles.action}>{lesson.title}</Text>
                      </Pressable>
                    )}
                    {status === 'completed' && <Text style={styles.muted}>Lección completada</Text>}
                    {isOpen && status !== 'locked' && status !== 'exercise' && (
                      <>
                        <Text style={styles.muted} selectable>{lesson.body}</Text>
                        {status === 'available' && (
                          <Action label={saving ? 'Guardando…' : saveError ? 'Reintentar guardado' : 'Marcar como completada'} disabled={saving}
                            onPress={() => complete(lesson, view.revision.id)} />
                        )}
                        {saveError !== '' && (
                          <>
                            <Text style={styles.muted} accessibilityLiveRegion="polite">{saveError}</Text>
                            <Action label="Actualizar temario" onPress={reload} />
                          </>
                        )}
                      </>
                    )}
                  </View>
                );
              })}
            </View>
          ))}
        </>
      )}
    </ScrollView>
  );
}

function learningError(error: unknown, fallback: string): string {
  return error instanceof Error && error.name === 'Error' ? error.message : fallback;
}

function EnrollButton({ courseId, runVerified, onViewCourses }: {
  courseId: string; runVerified: RunVerified; onViewCourses: () => void;
}) {
  const [busy, setBusy] = useState(false);
  const [done, setDone] = useState(false);
  const [message, setMessage] = useState('');

  async function enroll() {
    setBusy(true);
    setMessage('');
    try {
      const result = await runVerified((token, signal) => enrollments.enroll(courseId, token, signal));
      if (result) setDone(true);
    } catch (error) {
      setMessage(error instanceof Error && error.name === 'Error' ? error.message : 'No se pudo completar la matrícula.');
    } finally {
      setBusy(false);
    }
  }

  return done ? (
    <>
      <Text style={styles.muted} accessibilityLiveRegion="polite">Ya tienes una matrícula en este curso.</Text>
      <Action label="Ver mis cursos" onPress={onViewCourses} />
    </>
  ) : (
    <>
      {message !== '' && <Text style={styles.muted} accessibilityLiveRegion="polite">{message}</Text>}
      <Action label={busy ? 'Matriculando…' : message ? 'Reintentar matrícula' : 'Matricularme'}
        onPress={enroll} disabled={busy} />
    </>
  );
}

function FilterRow({ label, options, value, onChange }: {
  label: string;
  options: { id: string; label: string }[];
  value?: string;
  onChange: (value?: string) => void;
}) {
  if (!options.length) return null;
  return (
    <View style={styles.filterRow}>
      <Text style={styles.filterLabel}>{label}</Text>
      <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={styles.chips}>
        {[{ id: undefined, label: 'Todas' }, ...options].map(option => {
          const selected = option.id === value;
          return (
            <Pressable
              key={option.id ?? 'all'}
              accessibilityRole="button"
              accessibilityLabel={`${label}: ${option.label}`}
              accessibilityState={{ selected }}
              style={[styles.chip, selected && styles.selectedChip]}
              onPress={() => onChange(option.id)}
            >
              <Ionicons name={option.id ? (label === 'Categoría' ? 'layers-outline' : 'pricetag-outline') : 'grid-outline'}
                size={17} color={selected ? colors.paper : colors.muted} />
              <Text style={[styles.chipText, selected && styles.selectedChipText]}>{option.label}</Text>
            </Pressable>
          );
        })}
      </ScrollView>
    </View>
  );
}

function CourseCard({ course, category, width, favorite, onFavorite, onPress }: {
  course: PublicCourse; category?: string; width: number; favorite: boolean;
  onFavorite: () => void; onPress: () => void;
}) {
  const index = course.id === 'f0000000-0000-4000-8000-000000000030' ? 0
    : course.id === 'f0000000-0000-4000-8000-000000000010' ? 1 : -1;
  const region = index === 0 ? { x: 256, y: 707, width: 312, height: 95 }
    : { x: 915, y: 716, width: 310, height: 86 };
  const brandName = course.companyBranding?.displayName || course.companyName;
  const accent = safeAccentColor(course.companyBranding, colors.purple);
  return (
    <View style={[styles.card, { width }]}>
      <Pressable accessibilityRole="button" accessibilityLabel={`Ver curso ${course.title}`} onPress={onPress}>
        <LinearGradient colors={['#362078', '#7545D1']} style={styles.cardCover}>
          {index >= 0 && <ReferenceArt region={region} width={width} height={138} />}
          {index < 0 && <Ionicons name="school-outline" size={62} color="#E5D7FF" />}
          {category && <View style={styles.categoryBadge}><Text style={styles.category}>{category}</Text></View>}
        </LinearGradient>
        <View style={styles.cardText}>
          <Text style={styles.courseTitle} accessibilityRole="header">{course.title}</Text>
          <View style={styles.cardFooter}>
            <View style={styles.brandRow}>
              <View style={[styles.brandDot, { backgroundColor: accent }]} />
              <Text style={styles.company}>{brandName}</Text>
            </View>
            <Text style={[styles.price, course.priceMinor === 0 && styles.free]}>{formatCoursePrice(course.priceMinor, course.currency)}</Text>
          </View>
        </View>
      </Pressable>
      <Pressable accessibilityRole="button" accessibilityLabel={favorite ? 'Quitar de favoritos' : 'Guardar en favoritos'}
        accessibilityState={{ selected: favorite }} onPress={onFavorite} style={styles.favorite}>
        <Ionicons name={favorite ? 'heart' : 'heart-outline'} color="#FFFFFF" size={23} />
      </Pressable>
    </View>
  );
}

function CourseDetail({ course, category, onBack, account, enrollmentAction }: {
  course: PublicCourse; category?: string; onBack: () => void; account: React.ReactNode; enrollmentAction: React.ReactNode;
}) {
  const { width } = useWindowDimensions();
  const wide = width >= 820;
  const [previewOpen, setPreviewOpen] = useState(false);
  const hasPreview = course.id === 'f0000000-0000-4000-8000-000000000030';
  const brandName = course.companyBranding?.displayName || course.companyName;
  const accent = safeAccentColor(course.companyBranding, colors.purple);

  return (
    <ScrollView contentContainerStyle={styles.layout}>
      <View style={styles.detailTop}>
        <Text style={styles.brand}>Nexora</Text>
        <Action label="Volver al catálogo" onPress={onBack} />
      </View>
      {account}
      <View style={[styles.hero, { borderLeftWidth: 6, borderLeftColor: accent }]}>
        {category && <Text style={styles.detailCategory}>{category}</Text>}
        <Text style={styles.title} accessibilityRole="header">{course.title}</Text>
        <Text style={styles.intro}>Por {brandName}</Text>
        {course.companyBranding?.tagline && <Text style={styles.detailCategory}>{course.companyBranding.tagline}</Text>}
      </View>
      <View style={[styles.detailLayout, wide && styles.detailWide]}>
        <View style={[styles.detailPanel, wide && styles.detailMain]}>
          <Text style={styles.panelTitle} accessibilityRole="header">
            {hasPreview ? 'Tu primer programa en Java' : 'Sobre el curso'}
          </Text>
          <Text style={styles.muted}>
            {hasPreview
              ? 'Empieza con un programa que escribe un saludo en la consola.'
              : 'Consulta la academia, la categoría y el precio de este curso.'}
          </Text>
          {hasPreview && <Action
            label={previewOpen ? 'Ocultar lección de muestra' : 'Ver lección de muestra'}
            onPress={() => setPreviewOpen(current => !current)}
          />}
          {previewOpen && (
            <View style={styles.lesson}>
              <Text style={styles.panelTitle}>Hola, mundo</Text>
              <Text style={styles.muted}>Guarda este código como Main.java. El método main es el punto de entrada del programa.</Text>
              <ScrollView horizontal style={styles.code}>
                <Text selectable style={styles.codeText}>{`public class Main {
    public static void main(String[] args) {
        System.out.println("Hola, mundo");
    }
}`}</Text>
              </ScrollView>
              <Text style={styles.muted}>Compila con javac Main.java y ejecuta java Main. La consola debe mostrar «Hola, mundo».</Text>
            </View>
          )}
        </View>
        <View style={[styles.detailPanel, wide && styles.detailAside]}>
          <Text style={styles.panelTitle} accessibilityRole="header">Datos del curso</Text>
          <Text style={styles.muted}>{course.companyName}</Text>
          {category && <Text style={styles.muted}>{category}</Text>}
          <Text style={styles.price}>{formatCoursePrice(course.priceMinor, course.currency)}</Text>
          {enrollmentAction}
        </View>
      </View>
    </ScrollView>
  );
}

function AuthForm({ mode, onChangeMode, onSignedIn, onBack, admin, rejected }: {
  mode: AuthMode;
  onChangeMode: (mode: AuthMode) => void;
  onSignedIn: (session: AuthSession) => void;
  onBack: () => void;
  admin?: boolean;
  rejected?: boolean;
}) {
  const signup = mode === 'signup';
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [message, setMessage] = useState('');
  const [busy, setBusy] = useState(false);

  const submit = async () => {
    if (busy) return;
    if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email.trim()) || !password ||
        (signup && password.length < 8)) {
      setMessage(signup ? 'Introduce un correo válido y una contraseña de al menos 8 caracteres.'
        : 'Introduce tu correo y contraseña.');
      return;
    }
    setBusy(true);
    setMessage('');
    try {
      if (signup) {
        const { session } = await auth.signUp(email.trim(), password);
        setPassword('');
        if (session) onSignedIn(session);
        else setMessage('Registro recibido. Si el servicio requiere confirmación, revisa tu correo antes de iniciar sesión.');
      } else {
        const session = await auth.signIn(email.trim(), password);
        setPassword('');
        onSignedIn(session);
      }
    } catch (error) {
      setMessage(error instanceof Error ? error.message : 'No se pudo completar la solicitud.');
    } finally {
      setBusy(false);
    }
  };

  return (
    <ScrollView keyboardShouldPersistTaps="handled" contentContainerStyle={styles.layout}>
      <View style={styles.detailTop}>
        <Text style={styles.brand}>Nexora</Text>
        <Action label="Volver al catálogo" onPress={onBack} disabled={busy} />
      </View>
      <View style={styles.authPanel}>
        {admin && <Text style={styles.sectionTitle} accessibilityRole="header">Administración de cursos</Text>}
        <Text style={styles.panelTitle} accessibilityRole="header">{signup ? 'Crear cuenta' : 'Iniciar sesión'}</Text>
        {admin && <Text style={styles.muted}>Usa tu cuenta de Nexora para acceder a los cursos que administras.</Text>}
        {rejected && <Text style={styles.muted} accessibilityLiveRegion="polite">La sesión ha caducado o ya no es válida.</Text>}
        <Text style={styles.filterLabel}>Correo electrónico</Text>
        <TextInput style={styles.authInput} accessibilityLabel="Correo electrónico" value={email} onChangeText={setEmail}
          keyboardType="email-address" autoComplete="email" autoCapitalize="none" autoCorrect={false} editable={!busy} maxLength={254} />
        <Text style={styles.filterLabel}>Contraseña</Text>
        <TextInput style={styles.authInput} accessibilityLabel="Contraseña" value={password} onChangeText={setPassword}
          secureTextEntry autoComplete={signup ? 'new-password' : 'current-password'} editable={!busy} maxLength={128}
          onSubmitEditing={submit} />
        {message ? <Text style={styles.muted} accessibilityLiveRegion="polite">{message}</Text> : null}
        <Pressable accessibilityRole="button" disabled={busy} style={[styles.button, busy && styles.disabled]} onPress={submit}>
          <Text style={styles.buttonText}>{busy ? 'Enviando…' : signup ? 'Registrarse' : 'Iniciar sesión'}</Text>
        </Pressable>
        <Pressable accessibilityRole="button" disabled={busy} onPress={() => {
          setPassword('');
          setMessage('');
          onChangeMode(signup ? 'signin' : 'signup');
        }}>
          <Text style={styles.action}>{signup ? 'Ya tengo cuenta' : 'Crear una cuenta'}</Text>
        </Pressable>
      </View>
    </ScrollView>
  );
}

function Action({ label, onPress, disabled }: { label: string; onPress: () => void; disabled?: boolean }) {
  return (
    <Pressable accessibilityRole="button" onPress={onPress} disabled={disabled}
      style={[styles.button, disabled && styles.disabled]}>
      <Text style={styles.buttonText}>{label}</Text>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  safeArea: { flex: 1, backgroundColor: colors.canvas },
  hidden: { display: 'none' },
  dashboard: { flex: 1, flexDirection: 'row' },
  main: { flex: 1, minWidth: 0 },
  list: { flex: 1 },
  layout: { width: '100%', maxWidth: 1240, alignSelf: 'center', paddingHorizontal: 24, paddingBottom: 36 },
  header: { gap: 24, marginTop: 24, marginBottom: 18 },
  sidebar: { width: 228, paddingHorizontal: 12, paddingVertical: 16, overflow: 'hidden' },
  sidebarArtwork: { position: 'absolute', bottom: 0, left: 0, opacity: 0.8 },
  sidebarBrand: { flexDirection: 'row', alignItems: 'center', gap: 12, paddingHorizontal: 18, marginBottom: 45 },
  sidebarName: { color: colors.paper, fontSize: 26, fontWeight: '800' },
  sidebarLinks: { gap: 6 },
  sidebarLink: { flexDirection: 'row', alignItems: 'center', gap: 14, minHeight: 52, paddingHorizontal: 14, borderRadius: 12 },
  sidebarActive: { backgroundColor: '#4C2B9E' },
  sidebarLabel: { color: colors.paper, fontWeight: '600', fontSize: 15 },
  topbar: { flexDirection: 'row', alignItems: 'center', flexWrap: 'wrap', gap: 10, paddingHorizontal: 16, paddingVertical: 8,
    minHeight: 67, borderBottomWidth: 1, borderBottomColor: colors.border, backgroundColor: colors.paper },
  mobileBrand: { flexDirection: 'row', alignItems: 'center', gap: 8, flexGrow: 1 },
  iconButton: { width: 38, height: 44, alignItems: 'center', justifyContent: 'center' },
  accountRow: { flexDirection: 'row', alignItems: 'center', justifyContent: 'flex-end', flexWrap: 'wrap', gap: 10, maxWidth: '100%' },
  accountLink: { minHeight: 44, justifyContent: 'center', paddingHorizontal: 6 },
  authPanel: { alignSelf: 'center', width: '100%', maxWidth: 480, padding: 24, gap: 12, borderRadius: 22,
    backgroundColor: colors.paper, borderColor: colors.border, borderWidth: 1 },
  authInput: { minHeight: 48, borderWidth: 1, borderColor: colors.border, borderRadius: 12,
    paddingHorizontal: 12, color: colors.ink, fontSize: 16 },
  disabled: { opacity: 0.6 },
  mark: { width: 36, height: 36, borderRadius: 12, alignItems: 'center', justifyContent: 'center', backgroundColor: colors.purple },
  markText: { color: colors.paper, fontSize: 20, fontWeight: '800' },
  brand: { flex: 1, color: colors.ink, fontSize: 21, fontWeight: '800', letterSpacing: -0.5 },
  action: { color: colors.purple, fontSize: 14, fontWeight: '700' },
  hero: { backgroundColor: colors.hero, borderRadius: 28, padding: 24, gap: 12 },
  title: { color: colors.paper, fontSize: 40, fontWeight: '800', letterSpacing: -1.6 },
  intro: { color: colors.mint, fontSize: 16, lineHeight: 23 },
  catalogHero: { borderRadius: 22, minHeight: 240, justifyContent: 'center', padding: 26, overflow: 'hidden' },
  heroContent: { gap: 12 },
  heroContentWide: { width: '59%' },
  heroArtwork: { position: 'absolute', right: 0, top: 0 },
  accentTitle: { color: '#C794FF' },
  searchBox: { minHeight: 48, flexDirection: 'row', alignItems: 'center', gap: 10, paddingHorizontal: 13,
    borderRadius: 13, backgroundColor: colors.paper },
  topSearch: { flex: 1, backgroundColor: '#EEEBF5', borderRadius: 28 },
  search: { color: colors.ink, fontSize: 15, minWidth: 0, minHeight: 46, flex: 1 },
  section: { flexDirection: 'row', alignItems: 'center', gap: 8, flexWrap: 'wrap' },
  sectionTitle: { flexGrow: 1, color: colors.ink, fontSize: 24, fontWeight: '800' },
  cardRow: { gap: 16 },
  detailTop: { flexDirection: 'row', alignItems: 'center', gap: 12, marginVertical: 16 },
  detailCategory: { color: colors.mint, fontWeight: '700' },
  detailLayout: { gap: 16, marginTop: 16 },
  detailWide: { flexDirection: 'row', alignItems: 'flex-start' },
  detailPanel: { padding: 22, gap: 12, alignItems: 'flex-start', borderRadius: 22, backgroundColor: colors.paper, borderColor: colors.border, borderWidth: 1 },
  detailMain: { flex: 1, minWidth: 0 },
  detailAside: { width: 240 },
  lesson: { gap: 12, alignSelf: 'stretch', marginTop: 8 },
  code: { alignSelf: 'stretch', backgroundColor: colors.hero, borderRadius: 12 },
  codeText: { color: colors.paper, fontFamily: Platform.OS === 'ios' ? 'Menlo' : 'monospace', padding: 14, lineHeight: 21 },
  filters: { gap: 18 },
  filterRow: { gap: 4 },
  filterLabel: { color: colors.muted, fontSize: 13, fontWeight: '700' },
  chips: { gap: 8, paddingVertical: 3 },
  chip: { paddingHorizontal: 14, minHeight: 44, flexDirection: 'row', gap: 8, alignItems: 'center', borderRadius: 24, backgroundColor: colors.paper, borderColor: colors.border, borderWidth: 1 },
  selectedChip: { backgroundColor: colors.purple, borderColor: colors.purple },
  chipText: { color: colors.muted, fontSize: 14, fontWeight: '600' },
  selectedChipText: { color: colors.paper },
  card: { backgroundColor: colors.paper, borderColor: colors.border, borderWidth: 1, borderRadius: 16, overflow: 'hidden', marginBottom: 16 },
  cardCover: { height: 138, alignItems: 'center', justifyContent: 'center', overflow: 'hidden' },
  categoryBadge: { position: 'absolute', top: 12, left: 12, borderRadius: 20, backgroundColor: colors.pale,
    paddingHorizontal: 10, paddingVertical: 6, maxWidth: '75%' },
  category: { color: colors.hero, fontSize: 12, fontWeight: '700' },
  cardText: { paddingHorizontal: 15, paddingVertical: 12, gap: 2 },
  favorite: { position: 'absolute', top: 8, right: 8, width: 40, height: 40, borderRadius: 20, backgroundColor: '#27154899', alignItems: 'center', justifyContent: 'center' },
  free: { color: '#067635' },
  courseTitle: { color: colors.ink, fontSize: 22, fontWeight: '800', letterSpacing: -0.35 },
  cardFooter: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 10, marginTop: 6 },
  brandRow: { flexDirection: 'row', alignItems: 'center', gap: 6, flexShrink: 1 },
  brandDot: { width: 10, height: 10, borderRadius: 5 },
  brandTagline: { color: colors.purple, fontSize: 13, fontWeight: '700' },
  unreadBadge: {
    position: 'absolute', top: 4, right: 2, minWidth: 16, height: 16, borderRadius: 8,
    paddingHorizontal: 4, backgroundColor: '#D92D20', alignItems: 'center', justifyContent: 'center',
  },
  unreadBadgeText: { color: colors.paper, fontSize: 10, fontWeight: '800' },
  company: { color: colors.muted, flexShrink: 1, fontSize: 15 },
  price: { color: colors.ink, fontSize: 15, fontWeight: '800' },
  panel: { padding: 24, gap: 12, borderRadius: 22, backgroundColor: colors.paper, borderColor: colors.border, borderWidth: 1, alignItems: 'flex-start' },
  panelTitle: { fontSize: 21, fontWeight: '800', color: colors.ink },
  muted: { color: colors.muted, fontSize: 15, lineHeight: 22 },
  pagination: { flexDirection: 'row', justifyContent: 'space-between', flexWrap: 'wrap', gap: 12, marginTop: 8 },
  button: { minHeight: 44, paddingHorizontal: 16, justifyContent: 'center', borderRadius: 14, backgroundColor: colors.purple },
  buttonText: { color: colors.paper, fontWeight: '700', fontSize: 15 },
});

import { useEffect, useRef, useState, useSyncExternalStore } from 'react';
import { StatusBar } from 'expo-status-bar';
import { Ionicons } from '@expo/vector-icons';
import { color as colors, displayFont, ui } from './src/design';
import { AccountLink, AuthSession, createAuthApi, readAccountLink } from './src/auth';
import { AccountCallbackScreen, AccountScreen } from './src/AccountScreen';
import { UserAdminPanel } from './src/UserAdminPanel';
import { createUserAdminApi, UserAdminAccess } from './src/userAdmin';
import { CourseCertificate, createCertificateApi } from './src/certificates';
import { createEnrollmentApi, Enrollment, EnrollmentPage } from './src/enrollments';
import { createIdentityApi } from './src/identity';
import { completedActivityKeys, createLearningApi, LearningView, Lesson, lessonLinks, textLessonStatus } from './src/learning';
import {
  createNotificationApi,
  InAppNotification,
  NotificationInboxPage,
  NotificationPreferences,
} from './src/notifications';
import { createSessionStore, RunVerified } from './src/session';
import { createCourseAdminApi } from './src/courseAdmin';
import { CourseAdminPanel } from './src/CourseAdminPanel';
import { createLessonMediaApi } from './src/lessonMedia';
import { LessonPdfs } from './src/LessonPdfs';
import {
  ActivityIndicator,
  FlatList,
  Modal,
  Linking,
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
const configuredApiUrl = process.env.EXPO_PUBLIC_API_URL?.trim();
const apiUrl = configuredApiUrl || (__DEV__ ? localApi : '');
const hostedApiConfigured = __DEV__ || hasHostedApi(apiUrl);

function hasHostedApi(value: string) {
  try {
    const url = new URL(value);
    const host = url.hostname.toLowerCase().replace(/\.$/, '');
    return url.protocol === 'https:' && !!host && !url.username && !url.password &&
      !host.startsWith('127.') && !host.endsWith('.localhost') &&
      !['localhost', '0.0.0.0', '10.0.2.2', '[::1]'].includes(host);
  } catch {
    return false;
  }
}
const api = createCatalogApi(apiUrl);
const identity = createIdentityApi(apiUrl);
const enrollments = createEnrollmentApi(apiUrl);
const learning = createLearningApi(apiUrl);
const certificates = createCertificateApi(apiUrl);
const notificationsApi = createNotificationApi(apiUrl);
const courseAdminApi = createCourseAdminApi(apiUrl);
const userAdminApi = createUserAdminApi(apiUrl);
const lessonMediaApi = createLessonMediaApi(apiUrl);
const auth = createAuthApi(
  process.env.EXPO_PUBLIC_AUTH_URL?.trim(),
  process.env.EXPO_PUBLIC_SUPABASE_PUBLISHABLE_KEY?.trim(),
  fetch,
  process.env.EXPO_PUBLIC_ACCOUNT_CALLBACK_URL?.trim() || (Platform.OS === 'web' && typeof window !== 'undefined' &&
    (window.location.protocol === 'https:' || ['localhost', '127.0.0.1'].includes(window.location.hostname))
    ? new URL('/auth/confirm', window.location.origin).href : undefined),
);
type AuthMode = 'signin' | 'signup' | 'recovery' | 'confirmation';
type EnrollmentAccess = {
  userId?: string;
  signIn?: () => void;
  runVerified: RunVerified;
};

type CourseState =
  | { kind: 'loading' }
  | { kind: 'error'; message: string }
  | { kind: 'ready'; page: CatalogPage };

export default function App() {
  if (!hostedApiConfigured) {
    return (
      <SafeAreaProvider>
        <SafeAreaView style={styles.safeArea}>
          <View style={styles.layout}>
            <Text accessibilityRole="header" style={styles.title}>Nexora no está configurada</Text>
            <Text style={styles.muted}>Esta compilación necesita la URL HTTPS de la API alojada.</Text>
          </View>
        </SafeAreaView>
      </SafeAreaProvider>
    );
  }
  return <ConfiguredApp />;
}

function ConfiguredApp() {
  const [mode, setMode] = useState<AuthMode>();
  const [adminPage, setAdminPage] = useState(isAdminPage);
  const [catalogMounted, setCatalogMounted] = useState(!adminPage);
  const [session] = useState(() => createSessionStore(async (token, signal) => {
    const verified = await identity.verify(token, signal);
    return verified && await identity.initialize(token, signal) ? verified : null;
  }, auth.signOut));
  const accountState = useSyncExternalStore(session.subscribe, session.getSnapshot);
  const [accountPage, setAccountPage] = useState<'account' | 'users'>();
  const [userAccess, setUserAccess] = useState<UserAdminAccess>();
  const [callback, setCallback] = useState<AccountLink | 'invalid'>();
  const [callbackVersion, setCallbackVersion] = useState(0);
  const [accountNotice, setAccountNotice] = useState('');
  const openInvitations = useRef(false);

  useEffect(() => {
    let active = true;
    const receive = (url: string) => {
      if (!active) return;
      const link = readAccountLink(url, Platform.OS === 'web' ? window.location.origin : undefined);
      if (link === undefined) return;
      if (Platform.OS === 'web') window.history.replaceState(null, '', '/');
      setAdminPage(false);
      setCallback(link);
      setCallbackVersion(version => version + 1);
      setMode(undefined);
    };
    if (Platform.OS === 'web') receive(window.location.href);
    else void Linking.getInitialURL().then(url => { if (url) receive(url); }).catch(() => undefined);
    const listener = Platform.OS === 'web' ? undefined : Linking.addEventListener('url', event => receive(event.url));
    return () => { active = false; listener?.remove(); };
  }, []);

  useEffect(() => {
    let active = true;
    setUserAccess(undefined);
    if (accountState.kind === 'verified') {
      if (openInvitations.current) { setAccountPage('account'); openInvitations.current = false; }
      void userAdminApi.access(session.runVerified).then(access => { if (active) setUserAccess(access); }).catch(() => undefined);
    } else if (accountState.kind === 'signedOut') {
      setAccountPage(undefined);
    }
    return () => { active = false; };
  }, [accountState, session]);

  useEffect(() => {
    if (Platform.OS !== 'web' || typeof window === 'undefined') return;
    const updatePage = () => { setAdminPage(isAdminPage()); setMode(undefined); setAccountPage(undefined); };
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
    setAccountPage(undefined);
  }

  const signedIn = (candidate: AuthSession) => { setAccountNotice(''); void session.start(candidate); setMode(undefined); };
  const passwordChanged = (message: string) => {
    session.clear();
    setCallback(undefined);
    setAccountPage(undefined);
    setAccountNotice(message);
    setMode('signin');
  };
  const canAdminUsers = userAccess && (userAccess.companyAvailable || userAccess.platformAvailable);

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
        <>
          <Pressable accessibilityRole="button" onPress={() => setAccountPage('account')} style={styles.accountLink}>
            <Text style={styles.action}>Mi cuenta</Text>
          </Pressable>
          {canAdminUsers && <Pressable accessibilityRole="button" onPress={() => setAccountPage('users')} style={styles.accountLink}>
            <Text style={styles.action}>Administrar usuarios</Text>
          </Pressable>}
        </>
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
          <View style={adminPage || mode || accountPage || callback ? styles.hidden : styles.main}>
            <Catalog account={account} enrollmentAccess={{
              userId: accountState.kind === 'verified' ? accountState.identity.userId : undefined,
              signIn: accountState.kind === 'signedOut' ? () => setMode('signin') : undefined,
              runVerified: session.runVerified,
            }} openWebAdmin={Platform.OS === 'web' ? () => navigate('/admin') : undefined} />
          </View>
        )}
        {adminPage && !accountPage && !callback && (accountState.kind === 'signedOut' ? (
          <AuthForm admin mode={mode ?? 'signin'} onChangeMode={setMode} onBack={() => navigate('/')} onSignedIn={signedIn}
            rejected={accountState.rejected} notice={accountNotice} />
        ) : (
          <View style={styles.main}>
            <View style={styles.topbar}>
              <Brand />
              <Action label="Volver al catálogo" onPress={() => navigate('/')} />
              {account}
            </View>
            {accountState.kind === 'verified' && <CourseAdminPanel key={accountState.identity.userId} api={courseAdminApi} media={lessonMediaApi}
              auth={auth} getTaxonomy={api.taxonomy} runVerified={session.runVerified} />}
          </View>
        ))}
        {!adminPage && mode && !callback && <AuthForm mode={mode} onChangeMode={setMode} onBack={() => setMode(undefined)}
          onSignedIn={signedIn} notice={accountNotice} />}
        {accountPage === 'account' && !callback && accountState.kind === 'verified' &&
          <AccountScreen email={accountState.email} run={session.runVerified} api={userAdminApi} auth={auth}
            onBack={() => setAccountPage(undefined)} onPasswordChanged={passwordChanged} />}
        {accountPage === 'users' && !callback && accountState.kind === 'verified' && canAdminUsers &&
          <UserAdminPanel access={userAccess} api={userAdminApi} run={session.runVerified} auth={auth} onBack={() => setAccountPage(undefined)} />}
        {callback && <AccountCallbackScreen key={callbackVersion} link={callback} auth={auth}
          onSignedIn={(candidate, invite) => { openInvitations.current = invite; setCallback(undefined); signedIn(candidate); }}
          onExit={() => { setCallback(undefined); setMode(accountState.kind === 'signedOut' ? 'signin' : undefined); }}
          onRetry={() => {
            setMode(callback !== 'invalid' && (callback.type === 'signup' || callback.type === 'email') ? 'confirmation' : 'recovery');
            setCallback(undefined);
          }}
          onPasswordChanged={passwordChanged} />}
      </SafeAreaView>
    </SafeAreaProvider>
  );
}

function isAdminPage() {
  return Platform.OS === 'web' && typeof window !== 'undefined' && /^\/admin\/?$/.test(window.location.pathname);
}

const navigation = [
  { label: 'Explorar cursos', icon: 'compass-outline', view: 'explore' },
  { label: 'Mis cursos', icon: 'book-outline', view: 'enrolled' },
  { label: 'Favoritos', icon: 'heart-outline', view: 'favorites' },
  { label: 'Administrar cursos', icon: 'settings-outline', view: 'admin' },
] as const;

type CatalogView = 'explore' | 'favorites' | 'enrolled' | 'notifications' | 'admin';

function Brand() {
  return (
    <View style={styles.brandLockup}>
      <View style={styles.mark}><Ionicons name="book-outline" size={20} color={colors.gold} /></View>
      <Text style={styles.brand}>Nexora</Text>
    </View>
  );
}

function CatalogNavigation({ view, onChange, signedIn, unread, compact }: {
  view: CatalogView; onChange: (view: CatalogView) => void; signedIn: boolean; unread: number; compact: boolean;
}) {
  return (
    <View style={styles.navigationSurface}>
      <View style={[styles.navigation, compact && styles.drawerLinks]}>
        {navigation.filter(link => signedIn || link.view !== 'admin').map(link => {
          const current = link.view === view;
          return (
            <Pressable key={link.view} accessibilityRole="button" accessibilityLabel={link.label} accessibilityState={{ selected: current }}
              onPress={() => onChange(link.view)} style={({ pressed }) => [
                styles.navLink, current && styles.navCurrent, pressed && ui.press,
              ]}>
              <Ionicons name={link.icon} size={18} color={current ? colors.accent : colors.muted} />
              <Text style={[styles.navLabel, current && styles.navLabelCurrent]}>
                {link.label}
              </Text>
            </Pressable>
          );
        })}
        {signedIn && (
          <Pressable accessibilityRole="button" accessibilityLabel={`Notificaciones (${unread} sin leer)`}
            accessibilityState={{ selected: view === 'notifications' }} onPress={() => onChange('notifications')}
            style={[styles.navLink, view === 'notifications' && styles.navCurrent]}>
            <Ionicons name="notifications-outline" size={18} color={colors.accent} />
            <Text style={styles.navLabel}>Notificaciones</Text>
            {unread > 0 && <Text style={styles.unreadBadgeText}>{unread > 99 ? '99+' : unread}</Text>}
          </Pressable>
        )}
      </View>
    </View>
  );
}

function SearchField({ search, onChange }: {
  search: string; onChange: (value: string) => void;
}) {
  return (
    <View style={styles.searchBox}>
      <Ionicons name="search-outline" size={21} color={colors.muted} />
      <TextInput style={styles.search} accessibilityLabel="Buscar por curso o academia en esta página"
        placeholder="Curso o academia" placeholderTextColor={colors.muted}
        value={search} onChangeText={onChange} returnKeyType="search" />
    </View>
  );
}

function Catalog({ account, enrollmentAccess, openWebAdmin }: {
  account: React.ReactNode; enrollmentAccess: EnrollmentAccess; openWebAdmin?: () => void;
}) {
  const { width } = useWindowDimensions();
  const contentWidth = Math.min(width, 1240);
  const compact = width < 600;
  const columns = contentWidth >= 900 ? 2 : 1;
  const [view, setView] = useState<CatalogView>('explore');
  const [menuOpen, setMenuOpen] = useState(false);
  const [favorites, setFavorites] = useState<Record<string, PublicCourse>>({});
  const changeView = (destination: CatalogView) => {
    setMenuOpen(false);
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
    <View style={styles.main}>
      <View style={styles.masthead}>
        <View style={styles.topbar}>
          <View style={styles.inline}>
            {compact && (
              <Pressable accessibilityRole="button" accessibilityLabel="Abrir menú de navegación"
                accessibilityState={{ expanded: menuOpen }} onPress={() => setMenuOpen(true)} style={styles.menuButton}>
                <Ionicons name="menu-outline" size={27} color={colors.ink} />
              </Pressable>
            )}
            <Brand />
          </View>
          {account}
        </View>
      </View>
      {compact ? (
        <Modal visible={menuOpen} transparent animationType="none" onRequestClose={() => setMenuOpen(false)}>
          <View style={styles.drawerOverlay}>
            <Pressable style={StyleSheet.absoluteFill} onPress={() => setMenuOpen(false)}
              importantForAccessibility="no" accessible={false} />
            <SafeAreaView style={styles.drawer} accessibilityViewIsModal>
              <View style={styles.drawerHeader}>
                <Text accessibilityRole="header" style={styles.resultsTitle}>Menú</Text>
                <Pressable accessibilityRole="button" accessibilityLabel="Cerrar menú de navegación"
                  onPress={() => setMenuOpen(false)} style={styles.menuButton}>
                  <Ionicons name="close-outline" size={24} color={colors.ink} />
                </Pressable>
              </View>
              <ScrollView>
                <CatalogNavigation view={view} onChange={changeView} signedIn={Boolean(enrollmentAccess.userId)}
                  unread={unreadNotifications} compact />
              </ScrollView>
            </SafeAreaView>
          </View>
        </Modal>
      ) : <CatalogNavigation view={view} onChange={changeView} signedIn={Boolean(enrollmentAccess.userId)}
        unread={unreadNotifications} compact={false} />}
    {view === 'admin' ? (
      enrollmentAccess.userId
        ? <CourseAdminPanel key={enrollmentAccess.userId} api={courseAdminApi} media={lessonMediaApi} auth={auth} getTaxonomy={api.taxonomy}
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
        <CourseCard course={item} category={categoryNames.get(item.categoryId ?? '')} twoColumns={columns === 2}
          onPress={() => setSelected(item)} favorite={Boolean(favorites[item.id])} onFavorite={() => toggleFavorite(item)} />
      )}
      ListHeaderComponent={
        <View style={styles.header}>
          {view === 'explore' ? (
            <View style={[styles.catalogHero, contentWidth >= 760 && styles.catalogHeroWide]}>
              <View style={[styles.heroContent, contentWidth >= 760 && styles.grow]}>
                <Text style={[styles.title, !compact && styles.titleWide]} accessibilityRole="header">Explorar cursos</Text>
                <Text style={styles.intro}>Encuentra formación por categoría y temática.</Text>
              </View>
              <View style={[styles.heroSearch, contentWidth >= 760 && styles.grow]}>
                <Text style={styles.searchCaption}>Buscar en esta página</Text>
                <SearchField search={search} onChange={setSearch} />
              </View>
            </View>
          ) : <View style={styles.pageHeading}>
            <Text style={styles.sectionTitle} accessibilityRole="header">Favoritos</Text>
            <SearchField search={search} onChange={setSearch} />
          </View>}
          {view === 'explore' && taxonomy && (
            <View style={styles.filters}>
              <FilterRow label="Categoría" options={taxonomy.categories} value={categoryId}
                onChange={value => { setOffset(0); setCategoryId(value); }} />
              <FilterRow label="Temática" options={taxonomy.topics} value={topicId}
                onChange={value => { setOffset(0); setTopicId(value); }} />
            </View>
          )}
          {view === 'explore' && taxonomyFailed && !taxonomy && <Text style={styles.muted}>Filtros temporalmente no disponibles.</Text>}
          <View style={styles.section}>
            {view === 'explore' && <Text style={styles.resultsTitle} accessibilityRole="header">Catálogo</Text>}
            {filtered && view === 'explore' && <Pressable accessibilityRole="button" onPress={clearFilters} style={styles.accountLink}>
              <Text style={styles.action}>Quitar filtros</Text>
            </Pressable>}
            <Pressable accessibilityRole="button" accessibilityLabel="Actualizar catálogo"
              onPress={() => setRefresh(previous => previous + 1)} style={styles.accountLink}>
              <View style={styles.inline}><Ionicons name="refresh-outline" size={17} color={colors.accent} />
                <Text style={styles.action}>Actualizar</Text></View>
            </Pressable>
          </View>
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
            <ActivityIndicator color={colors.accent} />
            <Text style={styles.muted}>Cargando cursos…</Text>
          </View>
        ) : catalog.kind === 'error' ? (
          <View style={[styles.panel, styles.panelError]} accessibilityLiveRegion="polite">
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
          <ActivityIndicator color={colors.accent} />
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
              <Pressable style={({ pressed }) => [styles.shelfRow, pressed && ui.press]} key={item.id}
                accessibilityRole="button" onPress={() => setSelected(item)}>
                <View style={styles.shelfIcon}><Ionicons name="book-outline" size={22} color={colors.accent} /></View>
                <View style={styles.grow}>
                  <Text style={styles.panelTitle}>{item.courseTitle ?? 'Curso con título no disponible'}</Text>
                  {issued && <Text style={styles.brandTagline}>Certificado emitido · {issued.certificateNumber}</Text>}
                </View>
                <Ionicons name="chevron-forward" size={18} color={colors.muted} />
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
    <View style={styles.certificate}>
      <View style={styles.inline}>
        <Ionicons name="ribbon-outline" size={21} color={colors.accent} />
        <Text style={styles.brandTagline}>{certificate.certificateNumber}</Text>
      </View>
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

      <View style={styles.wrappedControls}>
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
          <ActivityIndicator color={colors.accent} />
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
            <View key={item.id} style={[styles.noticeRow, !item.readAt && styles.noticeUnread]}>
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

      <View style={styles.preferences}>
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
      disabled={disabled} onPress={onToggle} style={({ pressed }) => [
        styles.preference, disabled && ui.disabled, pressed && ui.press,
      ]}>
      <Text style={[styles.chipText, styles.grow]}>{label}</Text>
      <View style={[styles.preferenceValue, value && styles.preferenceOn]}>
        <Ionicons name={value ? 'checkmark' : 'remove-outline'} size={16} color={value ? colors.paper : colors.ink} />
        <Text style={[styles.chipText, value && styles.selectedChipText]}>{value ? 'Sí' : 'No'}</Text>
      </View>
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

  async function complete(lesson: Lesson, revisionId: string, answers?: number[]) {
    if (savePending.current) return;
    savePending.current = true;
    setSaving(true);
    setSaveError('');
    try {
      if (answers) {
        const result = await runVerified((token, signal) =>
          learning.attempt(course.courseId, revisionId, lesson.id, answers, token, signal));
        if (result) setView(current => current?.revision.id === revisionId
          ? { ...current, progress: result.progress, attempts: [...(current.attempts ?? []), result.attempt] } : current);
      } else {
        const progress = await runVerified((token, signal) =>
          learning.complete(course.courseId, revisionId, lesson.id, token, signal));
        if (progress) setView(current => current?.revision.id === revisionId ? { ...current, progress } : current);
      }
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
    <ScrollView contentContainerStyle={[styles.layout, styles.study, styles.header]}>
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
          <ActivityIndicator color={colors.accent} />
          <Text style={styles.muted}>Cargando temario…</Text>
        </View>
      ) : (
        <>
          <View style={styles.progress}>
            <Text style={styles.panelTitle} accessibilityLiveRegion="polite">
              {view.progress.percent} % completado ({view.progress.completedLessons} de {view.progress.totalLessons} lecciones)
            </Text>
            <View style={styles.progressTrack} accessibilityRole="progressbar"
              accessibilityLabel="Progreso del curso" accessibilityValue={{ min: 0, max: 100, now: view.progress.percent }}>
              <View style={[styles.progressFill, { width: `${view.progress.percent}%` }]} />
            </View>
          </View>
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
            <View key={module.id} style={styles.module}>
              <Text style={styles.panelTitle} accessibilityRole="header">{module.title}</Text>
              {module.lessons.map(lesson => {
                const status = textLessonStatus(lesson, completed, view.canProgress);
                const isOpen = selected?.id === lesson.id;
                const locked = status === 'locked' ||
                  (status === 'exercise' && Boolean(lesson.prerequisiteKey && !completed.has(lesson.prerequisiteKey)));
                return (
                  <View key={lesson.id} style={styles.lessonRow}>
                    {locked ? (
                      <>
                        <Text style={styles.panelTitle}>{lesson.title}</Text>
                        <Text style={styles.muted}>Completa primero la lección requerida.</Text>
                      </>
                    ) : (
                      <Pressable accessibilityRole="button" accessibilityState={{ expanded: isOpen }} disabled={saving} style={styles.lessonButton}
                        onPress={() => { setSelected(isOpen ? undefined : lesson); setSaveError(''); }}>
                        <Text style={[styles.action, styles.grow]}>{lesson.title}</Text>
                        <Ionicons name={isOpen ? 'chevron-up' : 'chevron-down'} size={18} color={colors.accent} />
                      </Pressable>
                    )}
                    {status === 'completed' && <Text style={styles.muted}>Lección completada</Text>}
                    {status === 'exercise' && !locked && <Text style={styles.muted}>
                      {completed.has(lesson.activityKey) ? 'Ejercicio completado.' : 'Ejercicio pendiente.'}
                    </Text>}
                    {isOpen && !locked && (
                      <>
                        {lesson.body && <Text style={styles.reading} selectable>{lesson.body}</Text>}
                        {lessonLinks(lesson).map(url => <Action key={url} label={url}
                          onPress={() => { Linking.openURL(url).catch(() => setSaveError('No se pudo abrir el recurso.')); }} />)}
                        <LessonPdfs key={lesson.id} api={lessonMediaApi} runVerified={runVerified} lessonId={lesson.id} />
                        {status === 'exercise' && lesson.exercise && (
                          <ExerciseForm key={lesson.id + '-exercise'} exercise={lesson.exercise}
                            lastScore={view.attempts?.filter(attempt => attempt.lessonId === lesson.id).at(-1)?.scorePercent}
                            enabled={view.canProgress && !saving && !completed.has(lesson.activityKey)}
                            submit={answers => complete(lesson, view.revision.id, answers)} />
                        )}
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

function ExerciseForm({ exercise, lastScore, enabled, submit }: {
  exercise: NonNullable<Lesson['exercise']>; lastScore?: number; enabled: boolean; submit: (answers: number[]) => void;
}) {
  const [answers, setAnswers] = useState<Record<number, number>>({});
  return (
    <View style={styles.lesson}>
      {lastScore !== undefined && <Text style={styles.muted} accessibilityLiveRegion="polite">Último intento: {lastScore} %</Text>}
      {enabled && exercise.questions.map((question, index) => (
        <View key={index}>
          <Text style={styles.panelTitle}>{question.prompt}</Text>
          {question.options.map((option, choice) => (
            <Pressable key={choice} accessibilityRole="radio" accessibilityState={{ checked: answers[index] === choice }}
              style={styles.lessonButton} onPress={() => setAnswers(current => ({ ...current, [index]: choice }))}>
              <Text style={styles.action}>{answers[index] === choice ? '● ' : '○ '}{option}</Text>
            </Pressable>
          ))}
        </View>
      ))}
      {enabled && <Action label="Enviar respuestas" disabled={Object.keys(answers).length !== exercise.questions.length}
        onPress={() => submit(exercise.questions.map((_, index) => answers[index]))} />}
    </View>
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

function CourseCard({ course, category, twoColumns, favorite, onFavorite, onPress }: {
  course: PublicCourse; category?: string; twoColumns: boolean; favorite: boolean;
  onFavorite: () => void; onPress: () => void;
}) {
  const brandName = course.companyBranding?.displayName || course.companyName;
  const accent = safeAccentColor(course.companyBranding, colors.accent);
  return (
    <View style={[styles.card, twoColumns && styles.cardColumn, { borderLeftColor: accent }]}>
      <Pressable accessibilityRole="button" accessibilityLabel={`Ver curso ${course.title}`} onPress={onPress}
        style={({ pressed }) => [styles.cardText, pressed && ui.press]}>
          {category && <Text style={styles.category}>{category}</Text>}
          <Text style={styles.courseTitle} accessibilityRole="header">{course.title}</Text>
          <View style={styles.cardFooter}>
            <Text style={styles.company}>{brandName}</Text>
            <Text style={[styles.price, course.priceMinor === 0 && styles.free]}>{formatCoursePrice(course.priceMinor, course.currency)}</Text>
          </View>
      </Pressable>
      <Pressable accessibilityRole="button"
        accessibilityLabel={`${favorite ? 'Quitar de favoritos' : 'Guardar en favoritos'}: ${course.title}`}
        accessibilityState={{ selected: favorite }} onPress={onFavorite} style={styles.favorite}>
        <Ionicons name={favorite ? 'heart' : 'heart-outline'} color={colors.accent} size={22} />
      </Pressable>
    </View>
  );
}

function CourseDetail({ course, category, onBack, account, enrollmentAction }: {
  course: PublicCourse; category?: string; onBack: () => void; account: React.ReactNode; enrollmentAction: React.ReactNode;
}) {
  const { width } = useWindowDimensions();
  const wide = width >= 820;
  const brandName = course.companyBranding?.displayName || course.companyName;
  const accent = safeAccentColor(course.companyBranding, colors.gold);

  return (
    <ScrollView contentContainerStyle={styles.layout}>
      <View style={styles.detailTop}>
        <Brand />
        <Action label="Volver al catálogo" onPress={onBack} />
      </View>
      {account}
      <View style={[styles.hero, styles.detailHero, { borderLeftColor: accent }]}>
        {category && <Text style={styles.detailCategory}>{category}</Text>}
        <Text style={[styles.title, wide && styles.titleWide]} accessibilityRole="header">{course.title}</Text>
        <Text style={styles.intro}>Por {brandName}</Text>
        {course.companyBranding?.tagline && <Text style={styles.detailCategory}>{course.companyBranding.tagline}</Text>}
      </View>
      <View style={[styles.detailLayout, wide && styles.detailWide]}>
        <View style={[styles.detailPanel, wide && styles.detailMain]}>
          <Text style={styles.panelTitle} accessibilityRole="header">Sobre el curso</Text>
          <Text style={styles.muted}>
            {course.description || 'Consulta la academia, la categoría y el precio de este curso.'}
          </Text>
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

function AuthForm({ mode, onChangeMode, onSignedIn, onBack, admin, rejected, notice }: {
  mode: AuthMode;
  onChangeMode: (mode: AuthMode) => void;
  onSignedIn: (session: AuthSession) => void;
  onBack: () => void;
  admin?: boolean;
  rejected?: boolean;
  notice?: string;
}) {
  const signup = mode === 'signup';
  const emailOnly = mode === 'recovery' || mode === 'confirmation';
  const heading = { signin: 'Iniciar sesión', signup: 'Crear cuenta', recovery: 'Recuperar contraseña', confirmation: 'Reenviar confirmación' }[mode];
  const { width } = useWindowDimensions();
  const wide = width >= 820;
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [message, setMessage] = useState('');
  const [busy, setBusy] = useState(false);
  const submitting = useRef(false);

  const submit = async () => {
    if (submitting.current) return;
    if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email.trim()) || (!emailOnly && !password)) {
      setMessage(emailOnly ? 'Introduce un correo válido.' : 'Introduce tu correo y contraseña.');
      return;
    }
    submitting.current = true;
    setBusy(true);
    setMessage('');
    try {
      if (mode === 'recovery' || mode === 'confirmation') {
        if (mode === 'recovery') await userAdminApi.requestRecovery(email.trim());
        else await auth.resendConfirmation(email.trim());
        setMessage('Si el correo puede recibir esta solicitud, te llegará un enlace. Revisa tu bandeja de entrada.');
      } else if (signup) {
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
      submitting.current = false;
      setBusy(false);
    }
  };

  return (
    <ScrollView keyboardShouldPersistTaps="handled" contentContainerStyle={styles.layout}>
      <View style={styles.detailTop}>
        <Brand />
        <Action label="Volver al catálogo" onPress={onBack} disabled={busy} />
      </View>
      <View style={[styles.access, wide && styles.accessWide]}>
        <View style={[styles.accessIntro, wide && styles.accessIntroWide]}>
          {admin && <Text style={styles.detailCategory}>Administración de cursos</Text>}
          <Text style={[styles.title, wide && styles.titleWide]} accessibilityRole="header">
            {heading}
          </Text>
          <Text style={styles.intro}>{admin
            ? 'Usa tu cuenta de Nexora para acceder a los cursos que administras.'
            : 'Accede a tus cursos, certificados y notificaciones.'}</Text>
        </View>
        <View style={styles.authPanel}>
          {rejected && <Text style={styles.muted} accessibilityLiveRegion="polite">La sesión ha caducado o ya no es válida.</Text>}
          {notice ? <Text style={styles.muted} accessibilityLiveRegion="polite">{notice}</Text> : null}
          <Text style={styles.filterLabel}>Correo electrónico</Text>
          <TextInput style={ui.input} accessibilityLabel="Correo electrónico" value={email} onChangeText={setEmail}
            keyboardType="email-address" autoComplete="email" autoCapitalize="none" autoCorrect={false} editable={!busy} maxLength={254} />
          {!emailOnly && <><Text style={styles.filterLabel}>Contraseña</Text>
          <TextInput style={ui.input} accessibilityLabel="Contraseña" value={password} onChangeText={setPassword}
            secureTextEntry autoComplete={signup ? 'new-password' : 'current-password'} editable={!busy} maxLength={128}
            onSubmitEditing={submit} /></>}
          {message ? <Text style={styles.muted} accessibilityLiveRegion="polite">{message}</Text> : null}
          <Pressable accessibilityRole="button" disabled={busy} style={[styles.button, busy && ui.disabled]} onPress={submit}>
            <Text style={styles.buttonText}>{busy ? 'Enviando…' : emailOnly ? 'Enviar enlace' : signup ? 'Registrarse' : 'Iniciar sesión'}</Text>
          </Pressable>
          <Pressable accessibilityRole="button" disabled={busy} style={styles.accountLink} onPress={() => {
            setPassword('');
            setMessage('');
            onChangeMode(mode === 'signin' ? 'signup' : 'signin');
          }}>
            <Text style={styles.action}>{mode === 'signin' ? 'Crear una cuenta' : 'Volver a iniciar sesión'}</Text>
          </Pressable>
          {mode === 'signin' && <>
            <Action label="Olvidé mi contraseña" disabled={busy} onPress={() => { setPassword(''); setMessage(''); onChangeMode('recovery'); }} />
            <Action label="Reenviar confirmación" disabled={busy} onPress={() => { setPassword(''); setMessage(''); onChangeMode('confirmation'); }} />
          </>}
        </View>
      </View>
    </ScrollView>
  );
}

function Action({ label, onPress, disabled }: { label: string; onPress: () => void; disabled?: boolean }) {
  return (
    <Pressable accessibilityRole="button" onPress={onPress} disabled={disabled}
      style={({ pressed }) => [styles.button, styles.actionButton, disabled && ui.disabled, pressed && ui.press]}>
      <Text style={styles.buttonText}>{label}</Text>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  safeArea: { flex: 1, backgroundColor: colors.canvas },
  hidden: { display: 'none' },
  main: { flex: 1, minWidth: 0 },
  grow: { flex: 1, minWidth: 0 },
  list: { flex: 1 },
  layout: {
    width: '100%', maxWidth: 1240, alignSelf: 'center', paddingHorizontal: 16, paddingBottom: 48,
  },
  study: { maxWidth: 900 },
  inline: { flexDirection: 'row', alignItems: 'center', gap: 8 },
  header: { gap: 20, marginTop: 24, marginBottom: 16 },
  masthead: { backgroundColor: colors.paper },
  topbar: {
    width: '100%', maxWidth: 1240, alignSelf: 'center', flexDirection: 'row', alignItems: 'center',
    justifyContent: 'space-between', flexWrap: 'wrap', gap: 8, paddingHorizontal: 16, paddingVertical: 8,
  },
  brandLockup: { flexDirection: 'row', alignItems: 'center', gap: 9, flexShrink: 0 },
  mark: { width: 35, height: 35, borderRadius: 5, alignItems: 'center', justifyContent: 'center', backgroundColor: colors.deep },
  menuButton: { width: 48, height: 48, alignItems: 'center', justifyContent: 'center' },
  drawerOverlay: { flex: 1, flexDirection: 'row', backgroundColor: colors.scrim },
  drawer: { width: '84%', maxWidth: 360, backgroundColor: colors.paper },
  drawerHeader: { minHeight: 52, paddingLeft: 16, flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between' },
  drawerLinks: { flexDirection: 'column', flexWrap: 'nowrap' },
  brand: { color: colors.ink, fontFamily: displayFont, fontSize: 24, fontWeight: '700', letterSpacing: -0.75 },
  navigationSurface: { borderBottomWidth: 1, borderColor: colors.rule, backgroundColor: colors.paper },
  navigation: {
    width: '100%', maxWidth: 1240, alignSelf: 'center', paddingHorizontal: 16, flexDirection: 'row', flexWrap: 'wrap', columnGap: 16,
  },
  navLink: {
    alignItems: 'center', flexDirection: 'row', gap: 6, minHeight: 44, paddingVertical: 9,
    borderBottomWidth: 3, borderBottomColor: 'transparent',
  },
  navCurrent: { borderBottomColor: colors.accent },
  navLabel: { color: colors.muted, fontSize: 14, fontWeight: '600' },
  navLabelCurrent: { color: colors.ink, fontWeight: '800' },
  unreadBadgeText: {
    color: colors.deep, backgroundColor: colors.gold, borderRadius: 5, paddingHorizontal: 5, fontSize: 12, fontWeight: '700',
  },
  accountRow: {
    flexDirection: 'row', alignItems: 'center', flexWrap: 'wrap', gap: 8, flexShrink: 1, maxWidth: '100%',
  },
  accountLink: { minHeight: 44, justifyContent: 'center', paddingHorizontal: 4 },
  access: { width: '100%', maxWidth: 900, alignSelf: 'center', marginVertical: 24 },
  accessWide: { flexDirection: 'row', alignItems: 'stretch' },
  accessIntro: { backgroundColor: colors.deep, borderTopColor: colors.gold, borderTopWidth: 4, padding: 22, gap: 12 },
  accessIntroWide: { flex: 1, padding: 36, justifyContent: 'center' },
  authPanel: {
    flex: 1, backgroundColor: colors.paper, padding: 22, gap: 10, borderWidth: 1, borderColor: colors.rule,
  },
  action: { color: colors.accent, fontSize: 15, fontWeight: '700' },
  hero: { backgroundColor: colors.deep, padding: 24, gap: 12 },
  detailHero: { borderLeftWidth: 5, marginTop: 14 },
  title: { color: colors.paper, fontFamily: displayFont, fontSize: 38, fontWeight: '400', letterSpacing: -1.3 },
  titleWide: { fontSize: 55, letterSpacing: -2 },
  intro: { color: colors.onDark, fontSize: 16, lineHeight: 24, maxWidth: 445 },
  catalogHero: {
    backgroundColor: colors.deep, borderTopWidth: 4, borderTopColor: colors.gold, padding: 20, gap: 18,
  },
  catalogHeroWide: { flexDirection: 'row', alignItems: 'center', padding: 36, gap: 36 },
  heroContent: { gap: 8 },
  heroSearch: { gap: 8 },
  searchCaption: { color: colors.onDark, fontSize: 14, fontWeight: '600' },
  searchBox: {
    minHeight: 49, flexDirection: 'row', alignItems: 'center', gap: 10, paddingHorizontal: 12,
    backgroundColor: colors.paper, borderRadius: 5, borderColor: colors.outline, borderWidth: 1,
  },
  search: { color: colors.ink, fontSize: 16, minWidth: 0, minHeight: 46, flex: 1 },
  pageHeading: { gap: 12 },
  section: {
    flexDirection: 'row', alignItems: 'center', gap: 12, flexWrap: 'wrap',
    borderBottomWidth: 1, borderColor: colors.rule, paddingBottom: 2,
  },
  sectionTitle: { color: colors.ink, fontFamily: displayFont, fontSize: 34, letterSpacing: -0.7, flexShrink: 1 },
  resultsTitle: { flexGrow: 1, color: colors.ink, fontFamily: displayFont, fontSize: 28 },
  cardRow: { gap: 16 },
  detailTop: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 12, marginTop: 16 },
  detailCategory: { color: colors.gold, fontSize: 14, fontWeight: '700' },
  detailLayout: { gap: 16, marginTop: 16 },
  detailWide: { flexDirection: 'row', alignItems: 'flex-start' },
  detailPanel: {
    padding: 18, gap: 12, alignItems: 'flex-start', borderRadius: 5, backgroundColor: colors.paper,
    borderColor: colors.rule, borderWidth: 1,
  },
  detailMain: { flex: 1, minWidth: 0 },
  detailAside: { width: 270 },
  lesson: { gap: 12, alignSelf: 'stretch', marginTop: 8 },
  module: { backgroundColor: colors.paper, padding: 18, gap: 8, borderTopWidth: 2, borderColor: colors.accent },
  lessonRow: { borderTopWidth: 1, borderColor: colors.rule, paddingVertical: 8, gap: 8 },
  lessonButton: { flexDirection: 'row', gap: 8, alignItems: 'center', minHeight: 44 },
  reading: { color: colors.ink, fontFamily: displayFont, fontSize: 19, lineHeight: 29, maxWidth: 680, marginBottom: 10 },
  filters: { gap: 10 },
  filterRow: { gap: 4 },
  filterLabel: { color: colors.ink, fontSize: 14, fontWeight: '700' },
  chips: { gap: 6, paddingVertical: 3, paddingHorizontal: 2 },
  wrappedControls: { flexDirection: 'row', flexWrap: 'wrap', gap: 8 },
  chip: {
    paddingHorizontal: 12, minHeight: 44, flexDirection: 'row', gap: 7, alignItems: 'center', borderRadius: 5,
    backgroundColor: colors.paper, borderColor: colors.outline, borderWidth: 1,
  },
  selectedChip: { backgroundColor: colors.accent, borderColor: colors.accent },
  chipText: { color: colors.ink, fontSize: 14, fontWeight: '600', flexShrink: 1 },
  selectedChipText: { color: colors.paper },
  card: {
    backgroundColor: colors.paper, borderColor: colors.rule, borderWidth: 1, borderLeftWidth: 4, borderRadius: 5,
    marginBottom: 12, flexDirection: 'row', alignItems: 'flex-start',
  },
  cardColumn: { flex: 1, maxWidth: '49%' },
  cardText: { flex: 1, minWidth: 0, minHeight: 114, justifyContent: 'center', padding: 14, gap: 5 },
  category: { color: colors.accent, fontSize: 13, fontWeight: '700' },
  favorite: { margin: 8, width: 44, height: 44, borderRadius: 5, alignItems: 'center', justifyContent: 'center', backgroundColor: colors.tint },
  free: { color: colors.accent },
  courseTitle: { color: colors.ink, fontFamily: displayFont, fontSize: 25, letterSpacing: -0.35 },
  cardFooter: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 8 },
  company: { color: colors.muted, flexShrink: 1, fontSize: 14 },
  price: { color: colors.ink, fontSize: 15, fontWeight: '800' },
  brandTagline: { color: colors.accent, fontSize: 14, fontWeight: '700' },
  shelfRow: {
    flexDirection: 'row', alignItems: 'center', gap: 14, padding: 14, backgroundColor: colors.paper,
    borderTopWidth: 1, borderBottomWidth: 1, borderColor: colors.rule,
  },
  shelfIcon: { width: 44, height: 44, backgroundColor: colors.tint, alignItems: 'center', justifyContent: 'center', borderRadius: 5 },
  certificate: { padding: 20, gap: 8, backgroundColor: colors.tint, borderTopWidth: 4, borderTopColor: colors.gold },
  noticeRow: { padding: 16, gap: 8, alignItems: 'flex-start', backgroundColor: colors.paper, borderBottomWidth: 1, borderColor: colors.rule },
  noticeUnread: { borderLeftWidth: 4, borderLeftColor: colors.accent },
  preferences: { padding: 16, gap: 8, backgroundColor: colors.paper, borderTopWidth: 2, borderColor: colors.accent },
  preference: {
    minHeight: 48, flexDirection: 'row', alignItems: 'center', gap: 8,
    borderTopWidth: 1, borderColor: colors.rule, paddingVertical: 5,
  },
  preferenceValue: {
    minWidth: 62, flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center',
    gap: 6, backgroundColor: colors.tint, borderRadius: 5, paddingVertical: 6, paddingHorizontal: 8,
  },
  preferenceOn: { backgroundColor: colors.accent },
  progress: { backgroundColor: colors.tint, gap: 12, padding: 16 },
  progressTrack: { backgroundColor: colors.paper, borderRadius: 5, overflow: 'hidden', height: 9 },
  progressFill: { backgroundColor: colors.accent, height: '100%' },
  panel: {
    padding: 18, gap: 10, borderLeftWidth: 3, borderColor: colors.outline,
    backgroundColor: colors.paper, alignItems: 'flex-start',
  },
  panelError: { borderColor: colors.danger, backgroundColor: colors.errorTint },
  panelTitle: { fontSize: 20, fontWeight: '700', color: colors.ink },
  muted: { color: colors.muted, fontSize: 15, lineHeight: 23, flexShrink: 1 },
  pagination: { flexDirection: 'row', justifyContent: 'space-between', flexWrap: 'wrap', gap: 12, marginTop: 8 },
  button: {
    minHeight: 44, paddingHorizontal: 13, paddingVertical: 8, justifyContent: 'center', flexShrink: 1,
    borderRadius: 5, backgroundColor: colors.accent,
  },
  actionButton: { alignSelf: 'flex-start' },
  buttonText: { color: colors.paper, fontWeight: '700', fontSize: 15 },
});

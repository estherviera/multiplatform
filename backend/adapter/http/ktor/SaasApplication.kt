package com.nexora.backend.adapter.http.ktor

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.KotlinModule
import com.nexora.backend.adapter.auth.CachingJwksKeyProvider
import com.nexora.backend.adapter.auth.HttpJwksFetcher
import com.nexora.backend.adapter.auth.NimbusJwtAccessTokenVerifier
import com.nexora.backend.adapter.auth.SupabaseAuthSessionVerifier
import com.nexora.backend.application.auth.AccessTokenVerifier
import com.nexora.backend.application.auth.DefaultGlobalAdminAuthorizer
import com.nexora.backend.application.auth.AccountAdministration
import com.nexora.backend.application.auth.AccountAdministrationRepository
import com.nexora.backend.application.auth.GlobalAdminAuthorizer
import com.nexora.backend.domain.auth.GlobalAdminAuthorizationResult
import com.nexora.backend.domain.auth.GlobalAdminDenialReason
import com.nexora.backend.application.auth.GlobalAdminPolicyConfig
import com.nexora.backend.application.auth.TokenVerificationResult
import com.nexora.backend.application.certificates.CertificateService
import com.nexora.backend.application.notifications.NotificationService
import com.nexora.backend.application.courses.ChangeCoursePublication
import com.nexora.backend.application.courses.CourseTaxonomy
import com.nexora.backend.application.courses.ListPublicCourses
import com.nexora.backend.application.courses.ManageDraftCourse
import com.nexora.backend.application.courses.CreateDraftCourse
import com.nexora.backend.application.courses.EditDraftCourse
import com.nexora.backend.application.courses.StaffCourseAdministration
import com.nexora.backend.application.courses.PlatformCourseAdministration
import com.nexora.backend.application.enrollment.EnrollmentService
import com.nexora.backend.application.learning.LearningService
import com.nexora.backend.application.media.PrivateMediaService
import com.nexora.backend.application.chat.TutorChatService
import com.nexora.backend.application.community.CommunityService
import com.nexora.backend.application.companyfeed.CompanyFeedService
import com.nexora.backend.application.companymedia.CompanyResourceService
import com.nexora.backend.application.companymedia.CompanyVideoService
import com.nexora.backend.application.favorites.CourseFavoriteService
import com.nexora.backend.application.health.HealthService
import com.nexora.backend.application.health.authProjectReference
import com.nexora.backend.application.multitenant.CompanyBrandingService
import com.nexora.backend.application.multitenant.CompanyQueryService
import com.nexora.backend.application.multitenant.MembershipManagementService
import com.nexora.backend.application.multitenant.ProfileService
import com.nexora.backend.application.platform.PlatformCompanyService
import com.nexora.backend.application.platform.PlatformRateLimiter
import com.nexora.backend.application.reporting.CompanyReportingService
import com.nexora.backend.bootstrap.AppConfig
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.serialization.jackson.jackson
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.callid.CallId
import io.ktor.server.plugins.callid.callIdMdc
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.routing.Route
import io.ktor.server.routing.routing
import java.net.URI
import java.time.Duration
import java.util.UUID
import org.slf4j.event.Level

private val SAFE_REQUEST_ID_REGEX = Regex("^[A-Za-z0-9._-]{1,64}$")

fun Application.nexoraSaasModule(
    config: AppConfig,
    healthService: HealthService = HealthService(
        config.serviceName,
        config.environment.wireName,
        info = listOfNotNull(authProjectReference(config.auth?.issuer)?.let { "authProject" to it }).toMap(),
    ),
    accessTokenVerifier: AccessTokenVerifier = defaultAccessTokenVerifier(config),
    profileService: ProfileService? = null,
    companyQueryService: CompanyQueryService? = null,
    membershipManagementService: MembershipManagementService? = null,
    companyBrandingService: CompanyBrandingService? = null,
    companyReportingService: CompanyReportingService? = null,
    certificateService: CertificateService? = null,
    notificationService: NotificationService? = null,
    globalAdminAuthorizer: GlobalAdminAuthorizer = defaultGlobalAdminAuthorizer(config, accessTokenVerifier),
    platformCompanyService: PlatformCompanyService? = null,
    platformRateLimiter: PlatformRateLimiter = PlatformRateLimiter(
        maxRequestsPerCaller = config.platformRateLimitMaxRequests,
        maxGlobalRequests = maxOf(config.platformRateLimitMaxRequests * 3, PlatformRateLimiter.DEFAULT_MAX_GLOBAL_REQUESTS),
        window = Duration.ofSeconds(config.platformRateLimitWindowSeconds),
    ),
    clientIpResolver: ClientIpResolver = ClientIpResolver(config.trustedProxies),
    createDraftCourse: CreateDraftCourse? = null,
    editDraftCourse: EditDraftCourse? = null,
    manageDraftCourse: ManageDraftCourse? = null,
    changeCoursePublication: ChangeCoursePublication? = null,
    listPublicCourses: ListPublicCourses? = null,
    readCourseTaxonomy: (suspend () -> CourseTaxonomy)? = null,
    enrollmentService: EnrollmentService? = null,
    learningService: LearningService? = null,
    communityService: CommunityService? = null,
    tutorChatService: TutorChatService? = null,
    privateMediaService: PrivateMediaService? = null,
    staffCourseAdministration: StaffCourseAdministration? = null,
    platformCourseAdministration: PlatformCourseAdministration? = null,
    accountRepository: AccountAdministrationRepository? = null,
    accountAdministration: AccountAdministration? = null,
    companyFeedService: CompanyFeedService? = null,
    companyVideoService: CompanyVideoService? = null,
    companyResourceService: CompanyResourceService? = null,
    courseFavoriteService: CourseFavoriteService? = null,
    additionalRoutes: Route.() -> Unit = {},
) {
    install(CallId) {
        retrieveFromHeader(HttpHeaders.XRequestId)
        verify { it.matches(SAFE_REQUEST_ID_REGEX) }
        generate { UUID.randomUUID().toString() }
        replyToHeader(HttpHeaders.XRequestId)
    }

    install(CallLogging) {
        level = Level.INFO
        callIdMdc("requestId")
    }

    install(ContentNegotiation) {
        jackson {
            registerModule(KotlinModule.Builder().build())
            registerModule(JavaTimeModule())
            setDefaultPropertyInclusion(JsonInclude.Include.NON_NULL)
            disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        }
    }

    if (config.corsAllowedOrigins.isNotEmpty()) {
        install(CORS) {
            allowMethod(HttpMethod.Get)
            allowMethod(HttpMethod.Post)
            allowMethod(HttpMethod.Put)
            allowMethod(HttpMethod.Patch)
            allowMethod(HttpMethod.Delete)
            allowMethod(HttpMethod.Options)
            allowHeader(HttpHeaders.Authorization)
            allowHeader(HttpHeaders.ContentType)
            allowHeader(HttpHeaders.XRequestId)
            allowHeader("Idempotency-Key")
            allowHeader("Last-Event-ID")
            exposeHeader(HttpHeaders.XRequestId)
            exposeHeader("X-Idempotency-Replayed")
            config.corsAllowedOrigins.forEach { origin ->
                val uri = URI(origin)
                val hostWithPort = if (uri.port != -1) "${uri.host}:${uri.port}" else uri.host
                allowHost(hostWithPort, schemes = listOf(uri.scheme.lowercase()))
            }
        }
    }

    configureErrorHandling()
    val protectedGlobalAuthorizer = accountRepository?.let { repository ->
        object : GlobalAdminAuthorizer {
            override suspend fun authorize(rawAccessToken: String?, correlationId: String?, operation: String):
                GlobalAdminAuthorizationResult {
                val result = globalAdminAuthorizer.authorize(rawAccessToken, correlationId, operation)
                if (result !is GlobalAdminAuthorizationResult.Authorized) return result
                return try {
                    if (repository.allowed(result.principal.userId, result.principal.sessionId)) result
                    else GlobalAdminAuthorizationResult.Denied(GlobalAdminDenialReason.SESSION_REVOKED_OR_INVALID)
                } catch (_: java.sql.SQLException) {
                    GlobalAdminAuthorizationResult.Unavailable("account_verification_unavailable")
                }
            }
        }
    } ?: globalAdminAuthorizer
    configureJwtAuthentication(accessTokenVerifier, accountRepository?.let { repository -> { repository.allowed(it.userId, it.sessionId) } })

    routing {
        registerHealthRoutes(healthService, config.readinessToken)
        registerIdentityRoutes()
        registerAccountAdministrationRoutes(accountRepository, accountAdministration, protectedGlobalAuthorizer, config.globalAdmin?.globalAdminUserId, clientIpResolver)
        registerMultitenantRoutes(profileService, companyQueryService)
        registerMembershipManagementRoutes(membershipManagementService)
        registerCompanyBrandingRoutes(companyBrandingService)
        registerReportingRoutes(companyReportingService)
        registerCertificateRoutes(certificateService)
        registerNotificationRoutes(notificationService)
        registerCourseRoutes(createDraftCourse, editDraftCourse)
        registerCoursePublicationRoutes(manageDraftCourse, changeCoursePublication, listPublicCourses, readCourseTaxonomy)
        registerCourseAdministrationRoutes(
            staffCourseAdministration, platformCourseAdministration, protectedGlobalAuthorizer, config.globalAdmin?.globalAdminUserId, clientIpResolver,
        )
        registerEnrollmentRoutes(enrollmentService)
        registerLearningRoutes(learningService)
        registerCommunityRoutes(communityService, tutorChatService)
        registerPrivateMediaRoutes(privateMediaService)
        registerCompanyFeedRoutes(companyFeedService)
        registerCompanyMediaRoutes(companyVideoService, companyResourceService)
        registerFavoriteRoutes(courseFavoriteService)
        registerPlatformCompanyRoutes(protectedGlobalAuthorizer, platformCompanyService, platformRateLimiter, clientIpResolver)
        additionalRoutes()
    }
}

private fun defaultGlobalAdminAuthorizer(
    config: AppConfig,
    accessTokenVerifier: AccessTokenVerifier,
): GlobalAdminAuthorizer {
    val globalAdminConfig = config.globalAdmin
        ?: return DefaultGlobalAdminAuthorizer(
            config = GlobalAdminPolicyConfig.disabled(),
            accessTokenVerifier = accessTokenVerifier,
            sessionVerifier = null,
        )
    val sessionVerifier = SupabaseAuthSessionVerifier(
        userEndpointUri = globalAdminConfig.authUserUri,
        timeout = Duration.ofMillis(globalAdminConfig.authTimeoutMs),
        apiKey = globalAdminConfig.apiKey,
    )
    return DefaultGlobalAdminAuthorizer(
        config = globalAdminConfig.toPolicyConfig(),
        accessTokenVerifier = accessTokenVerifier,
        sessionVerifier = sessionVerifier,
    )
}

private fun defaultAccessTokenVerifier(config: AppConfig): AccessTokenVerifier {
    val authConfig = config.auth
        ?: return AccessTokenVerifier { TokenVerificationResult.Unavailable("auth_not_configured") }
    val fetcher = HttpJwksFetcher(
        jwksUri = authConfig.jwksUri,
        timeout = Duration.ofMillis(authConfig.jwksTimeoutMs),
    )
    val keyProvider = CachingJwksKeyProvider(
        fetcher = fetcher,
        cacheTtl = Duration.ofSeconds(authConfig.jwksCacheTtlSeconds),
        minRefreshInterval = Duration.ofSeconds(authConfig.jwksMinRefreshSeconds),
        maxKeys = authConfig.maxCachedKeys,
    )
    return NimbusJwtAccessTokenVerifier(
        config = authConfig,
        keyProvider = keyProvider,
    )
}

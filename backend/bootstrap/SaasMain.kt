package com.nexora.backend.bootstrap

import com.nexora.backend.adapter.persistence.postgres.PostgresAccountAdministration
import com.nexora.backend.application.auth.AccountAdministration

import com.nexora.backend.adapter.http.ktor.nexoraSaasModule
import com.nexora.backend.adapter.persistence.postgres.JdbcTransactionManager
import com.nexora.backend.adapter.persistence.postgres.PostgresCertificateRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresNotificationRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresCompanyQueryRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresCourseManagementRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresStaffCourseAdministration
import com.nexora.backend.adapter.persistence.postgres.PostgresPublicCourseCatalog
import com.nexora.backend.adapter.persistence.postgres.PostgresDraftCourseEditor
import com.nexora.backend.adapter.persistence.postgres.PostgresDraftCourseRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresEnrollmentRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresLearningRepository
import com.nexora.backend.application.enrollment.EnrollmentService
import com.nexora.backend.application.learning.LearningService
import com.nexora.backend.application.media.PrivateMediaService
import com.nexora.backend.adapter.persistence.postgres.PostgresPrivateMediaRepository
import com.nexora.backend.adapter.storage.ClamAvMediaScanner
import com.nexora.backend.adapter.storage.SupabasePrivateObjectStore
import com.nexora.backend.application.certificates.CertificateService
import com.nexora.backend.application.notifications.NotificationService
import com.nexora.backend.application.chat.TutorChatService
import com.nexora.backend.application.community.CommunityService
import com.nexora.backend.application.companyfeed.CompanyFeedService
import com.nexora.backend.application.companymedia.CompanyResourceService
import com.nexora.backend.application.companymedia.CompanyVideoConfig
import com.nexora.backend.application.companymedia.CompanyVideoService
import com.nexora.backend.application.favorites.CourseFavoriteService
import com.nexora.backend.adapter.persistence.postgres.PostgresCompanyFeedRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresCompanyMediaRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresCourseFavoriteRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresCommunityRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresCompanyBrandingRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresReportingRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresTutorChatRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresMembershipManagementRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresPlatformCompanyRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresPlatformPool
import com.nexora.backend.adapter.persistence.postgres.PostgresProfileRepository
import com.nexora.backend.adapter.persistence.postgres.PostgresRuntimePool
import com.nexora.backend.application.courses.ChangeCoursePublication
import com.nexora.backend.application.courses.CourseTaxonomy
import com.nexora.backend.application.courses.ListPublicCourses
import com.nexora.backend.application.courses.ManageDraftCourse
import com.nexora.backend.application.courses.CreateDraftCourse
import com.nexora.backend.application.courses.EditDraftCourse
import com.nexora.backend.application.courses.StaffCourseAdministration
import com.nexora.backend.application.health.HealthService
import com.nexora.backend.application.health.authProjectReference
import com.nexora.backend.application.health.ReadinessCheck
import com.nexora.backend.application.multitenant.CompanyBrandingService
import com.nexora.backend.application.multitenant.CompanyQueryService
import com.nexora.backend.application.multitenant.MembershipManagementService
import com.nexora.backend.application.multitenant.ProfileService
import com.nexora.backend.application.platform.PlatformCompanyService
import com.nexora.backend.application.reporting.CompanyReportingService
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger("com.nexora.backend.bootstrap.SaasMain")

/** `NEXORA_MEDIA_VIDEO_MAX_BYTES` (20 MB by default) and `NEXORA_STORAGE_QUOTA_BYTES` (1 GB, Supabase Free). */
internal fun companyVideoConfig(env: Map<String, String> = System.getenv()): CompanyVideoConfig {
    fun bytes(name: String, default: Long): Long = env[name]?.trim()?.takeIf { it.isNotEmpty() }?.let {
        requireNotNull(it.toLongOrNull()) { "$name must be a whole number of bytes" }
    } ?: default
    return CompanyVideoConfig(
        maxBytes = bytes("NEXORA_MEDIA_VIDEO_MAX_BYTES", CompanyVideoConfig.DEFAULT_VIDEO_MAX_BYTES),
        quotaBytes = bytes("NEXORA_STORAGE_QUOTA_BYTES", CompanyVideoConfig.DEFAULT_STORAGE_QUOTA_BYTES),
    )
}

fun main() {
    val config = AppConfig.fromEnv()
    val runtimePool = config.database?.let { dbConfig ->
        logger.info("Initializing PostgreSQL runtime pool with {}", dbConfig)
        PostgresRuntimePool.create(dbConfig, failFast = true)
    }
    val platformPool = config.platformDatabase?.let { platformDbConfig ->
        logger.info("Initializing PostgreSQL platform executor pool with {}", platformDbConfig)
        PostgresPlatformPool.create(platformDbConfig, failFast = true)
    }

    val readinessChecks = linkedMapOf<String, ReadinessCheck>()
    var profileService: ProfileService? = null
    var companyQueryService: CompanyQueryService? = null
    var membershipManagementService: MembershipManagementService? = null
    var accountRepository: PostgresAccountAdministration? = null
    var companyBrandingService: CompanyBrandingService? = null
    var companyReportingService: CompanyReportingService? = null
    var certificateService: CertificateService? = null
    var notificationService: NotificationService? = null
    var createDraftCourse: CreateDraftCourse? = null
    var editDraftCourse: EditDraftCourse? = null
    var staffCourseAdministration: StaffCourseAdministration? = null
    var manageDraftCourse: ManageDraftCourse? = null
    var changeCoursePublication: ChangeCoursePublication? = null
    var listPublicCourses: ListPublicCourses? = null
    var readCourseTaxonomy: (suspend () -> CourseTaxonomy)? = null
    var enrollmentService: EnrollmentService? = null
    var learningService: LearningService? = null
    var communityService: CommunityService? = null
    var tutorChatService: TutorChatService? = null
    var privateMediaService: PrivateMediaService? = null
    var companyFeedService: CompanyFeedService? = null
    var companyVideoService: CompanyVideoService? = null
    var companyResourceService: CompanyResourceService? = null
    var courseFavoriteService: CourseFavoriteService? = null
    if (runtimePool != null) {
        val transactionManager = JdbcTransactionManager(runtimePool)
        accountRepository = PostgresAccountAdministration(transactionManager, platformPool)
        val companyQueryRepo = PostgresCompanyQueryRepository()
        createDraftCourse = CreateDraftCourse(PostgresDraftCourseRepository(transactionManager))
        editDraftCourse = EditDraftCourse(PostgresDraftCourseEditor(transactionManager))
        staffCourseAdministration = PostgresStaffCourseAdministration(transactionManager)
        val courseRepository = PostgresCourseManagementRepository(transactionManager)
        val catalogRepository = PostgresPublicCourseCatalog(transactionManager)
        manageDraftCourse = ManageDraftCourse(courseRepository)
        changeCoursePublication = ChangeCoursePublication(courseRepository)
        listPublicCourses = ListPublicCourses(catalogRepository)
        readCourseTaxonomy = catalogRepository::taxonomy
        enrollmentService = EnrollmentService(transactionManager, PostgresEnrollmentRepository())
        learningService = LearningService(transactionManager, PostgresLearningRepository())
        privateMediaService = SupabasePrivateObjectStore.fromEnv()?.let { privateStore ->
            val scannerPort = System.getenv("NEXORA_MEDIA_SCANNER_PORT")?.toIntOrNull()
                ?: error("NEXORA_MEDIA_SCANNER_PORT is required when private storage is enabled")
            val scanner = ClamAvMediaScanner(scannerPort)
            val mediaRepository = PostgresCompanyMediaRepository()
            val videoConfig = companyVideoConfig()
            companyVideoService = CompanyVideoService(
                transactionManager, mediaRepository, requireNotNull(SupabasePrivateObjectStore.videosFromEnv()), scanner, videoConfig,
            )
            companyResourceService = CompanyResourceService(transactionManager, mediaRepository, privateStore, scanner, videoConfig.quotaBytes)
            PrivateMediaService(transactionManager, PostgresPrivateMediaRepository(), privateStore, scanner)
        }
        companyFeedService = CompanyFeedService(transactionManager, PostgresCompanyFeedRepository())
        courseFavoriteService = CourseFavoriteService(transactionManager, PostgresCourseFavoriteRepository())
        communityService = CommunityService(transactionManager, PostgresCommunityRepository())
        tutorChatService = TutorChatService(transactionManager, PostgresTutorChatRepository())
        readinessChecks["database"] = runtimePool.readinessCheck(transactionManager)
        profileService = ProfileService(transactionManager, PostgresProfileRepository())
        companyQueryService = CompanyQueryService(transactionManager, companyQueryRepo)
        membershipManagementService = MembershipManagementService(
            transactionManager = transactionManager,
            companyQueryRepository = companyQueryRepo,
            managementRepository = PostgresMembershipManagementRepository(),
        )
        companyBrandingService = CompanyBrandingService(
            transactionManager = transactionManager,
            companyQueryRepository = companyQueryRepo,
            brandingRepository = PostgresCompanyBrandingRepository(),
        )
        companyReportingService = CompanyReportingService(
            transactionManager = transactionManager,
            companyQueryRepository = companyQueryRepo,
            reportingRepository = PostgresReportingRepository(),
        )
        certificateService = CertificateService(
            transactionManager = transactionManager,
            companyQueryRepository = companyQueryRepo,
            certificateRepository = PostgresCertificateRepository(),
        )
        notificationService = NotificationService(
            transactionManager = transactionManager,
            notificationRepository = PostgresNotificationRepository(),
        )
    }
    val platformRepository = platformPool?.let(::PostgresPlatformCompanyRepository)
    val platformCompanyService = platformRepository?.let(::PlatformCompanyService)

    val healthService = HealthService(
        serviceName = config.serviceName,
        environment = config.environment.wireName,
        readinessChecks = readinessChecks,
        info = listOfNotNull(authProjectReference(config.auth?.issuer)?.let { "authProject" to it }).toMap(),
    )

    val server = embeddedServer(
        factory = Netty,
        host = config.host,
        port = config.port,
    ) {
        if (runtimePool != null || platformPool != null) {
            monitor.subscribe(ApplicationStopped) {
                logger.info("Closing PostgreSQL pools...")
                runtimePool?.close()
                platformPool?.close()
            }
        }
        nexoraSaasModule(
            config = config,
            healthService = healthService,
            profileService = profileService,
            companyQueryService = companyQueryService,
            membershipManagementService = membershipManagementService,
            companyBrandingService = companyBrandingService,
            companyReportingService = companyReportingService,
            certificateService = certificateService,
            notificationService = notificationService,
            createDraftCourse = createDraftCourse,
            editDraftCourse = editDraftCourse,
            manageDraftCourse = manageDraftCourse,
            changeCoursePublication = changeCoursePublication,
            listPublicCourses = listPublicCourses,
            readCourseTaxonomy = readCourseTaxonomy,
            enrollmentService = enrollmentService,
            learningService = learningService,
            communityService = communityService,
            tutorChatService = tutorChatService,
            privateMediaService = privateMediaService,
            platformCompanyService = platformCompanyService,
            staffCourseAdministration = staffCourseAdministration,
            platformCourseAdministration = platformRepository,
            accountRepository = accountRepository,
            companyFeedService = companyFeedService,
            companyVideoService = companyVideoService,
            companyResourceService = companyResourceService,
            courseFavoriteService = courseFavoriteService,
            accountAdministration = accountRepository?.let {
                AccountAdministration(it)
            },
        )
    }

    Runtime.getRuntime().addShutdownHook(
        Thread {
            logger.info("Stopping Nexora SaaS API...")
            try {
                server.stop(config.shutdownGracePeriodMs, config.shutdownTimeoutMs)
            } finally {
                runtimePool?.close()
                platformPool?.close()
            }
        },
    )

    logger.info("Starting Nexora SaaS API with {}", config)
    server.start(wait = true)
}

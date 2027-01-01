package app.snapsync.architecture

/**
 * The names docs and comments may use although no code of ours does: a platform's, a library's, a service's or a file
 * format's ([NamesExistTest]). A name nothing mentions any more fails the gate, so the list only holds what is needed.
 */
internal object PlatformNames {

    /** Apple's frameworks prefix their names, and no type of ours starts so; each of them needs no entry. */
    private val APPLE = Regex("""(?:NS|PH|UI|URL|NW|OS|DC)[A-Z]\w*""")

    fun isApples(name: String): Boolean = APPLE.matches(name)

    fun has(name: String): Boolean = isApples(name) || name in listed

    val listed: Set<String> = setOf(
        // Apple's that take no prefix.
        "CarPlay", "WidgetKit", "UserNotificationsUI", "UserDefaults", "SecItem", "DispatchQueue", "InfoPlist",
        "DTServiceHub", "CompleteUntilFirstUserAuthentication", "ChangeNotSupported", "InvalidResource",
        "MissingResource",
        // Android's.
        "ApplicationExitInfo", "AlertDialog", "ConnectivityController", "DefaultDatabaseErrorHandler", "DownloadInfo",
        "ForceStopRunnable", "SystemJobScheduler", "PopulateExtendedAttributes",
        // Kotlin's, Java's and Compose's.
        "OutOfMemoryError", "NoSuchMethodError", "NoWhenBranchMatchedException", "ConcurrentModificationException",
        "FileInputStream", "FileNotFoundException", "WatchService", "InfiniteTransition", "LocalAccessibilityManager",
        "DatePicker", "NotNull",
        // The libraries' and the tools'.
        "RealContainer", "ContainerHost", "ExecutableQuery", "SentryHttpTransport", "SerializationConstructorMarker",
        "PluginExceptionsKt", "JsonClassDiscriminator", "ExperimentalSerializationApi", "ForbiddenImport",
        // The photo formats' and the attestation certificates'.
        "DateTime", "DateTimeOriginal", "GCamera", "AuthorizationList", "RootOfTrust",
        "VerifiedBootState", "SelfSigned", "KeyAttestationCertPathValidator",
        // The services'.
        "EntityTooSmall", "ListMultipartUploads", "OriginResponseTimeout", "DeploymentKey", "NotCapable",
    )
}

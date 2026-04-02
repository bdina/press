package press.backend.api.dto

final case class ApiError(error: String, code: Option[String] = None)

final case class InitialSetupRequest(name: String, password: String, email: String)

final case class ServerInfo(
  announcement: Option[String],
  version: String,
  gitCommit: Option[String],
  allowRegistrations: Boolean,
  emailAddressRequired: Boolean,
  smtpEnabled: Boolean,
  demoAccountEnabled: Boolean,
  websocketEnabled: Boolean,
  websocketPingInterval: Long,
  treeReloadInterval: Long,
  forceRefreshCooldownDuration: Long,
  initialSetupRequired: Boolean,
  minimumPasswordLength: Int,
  pushNotificationsEnabled: Boolean
)

final case class SharingSettings(
  email: Boolean,
  gmail: Boolean,
  facebook: Boolean,
  twitter: Boolean,
  tumblr: Boolean,
  pocket: Boolean,
  instapaper: Boolean,
  buffer: Boolean
)

object SharingSettings:
  val default: SharingSettings =
    SharingSettings(false, false, false, false, false, false, false, false)

final case class Settings(
  readingMode: String,
  readingOrder: String,
  showRead: Boolean,
  sharingSettings: SharingSettings,
  scrollMarks: Boolean,
  customCss: Option[String],
  customJs: Option[String],
  language: Option[String],
  scrollSpeed: Option[Int],
  scrollMode: Option[String],
  entriesToKeepOnTopWhenScrolling: Option[Int],
  starIconDisplayMode: Option[String],
  externalLinkIconDisplayMode: Option[String],
  markAllAsReadConfirmation: Boolean,
  markAllAsReadNavigateToNextUnread: Boolean,
  customContextMenu: Boolean,
  mobileFooter: Boolean,
  unreadCountTitle: Boolean,
  unreadCountFavicon: Boolean,
  disablePullToRefresh: Boolean,
  primaryColor: Option[String]
)

object Settings:
  def defaultStored: Settings =
    Settings(
      readingMode = "ALL",
      readingOrder = "DESC",
      showRead = true,
      sharingSettings = SharingSettings.default,
      scrollMarks = true,
      customCss = None,
      customJs = None,
      language = None,
      scrollSpeed = None,
      scrollMode = None,
      entriesToKeepOnTopWhenScrolling = None,
      starIconDisplayMode = None,
      externalLinkIconDisplayMode = None,
      markAllAsReadConfirmation = false,
      markAllAsReadNavigateToNextUnread = false,
      customContextMenu = false,
      mobileFooter = false,
      unreadCountTitle = false,
      unreadCountFavicon = false,
      disablePullToRefresh = false,
      primaryColor = None
    )

final case class UserModel(
  id: Long,
  name: String,
  email: Option[String],
  enabled: Boolean,
  apiKey: Option[String],
  lastForceRefresh: Option[String],
  admin: Boolean,
  created: Option[String],
  lastLogin: Option[String]
)

final case class ProfileModificationRequest(
  currentPassword: String,
  newPassword: Option[String] = None,
  email: Option[String] = None,
  newApiKey: Option[Boolean] = None
)

final case class RegistrationRequest(name: String, password: String, email: String)

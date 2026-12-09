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
  previewAutoReadDelaySeconds: Int,
  previewMaxChars: Int,
  previewIncludeImages: Boolean,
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
  primaryColor: Option[String],
  treeRootLabel: Option[String]
)

object Settings:
  def defaultStored: Settings =
    Settings(
      readingMode = "UNREAD",
      readingOrder = "DESC",
      showRead = true,
      previewAutoReadDelaySeconds = 2,
      previewMaxChars = 2000,
      previewIncludeImages = true,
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
      primaryColor = None,
      treeRootLabel = None
    )

final case class UserModel(
  id: String,
  name: String,
  fullName: Option[String],
  email: Option[String],
  enabled: Boolean,
  apiKey: Option[String],
  lastForceRefresh: Option[String],
  admin: Boolean,
  passwordChangeRequired: Boolean,
  created: Option[String],
  lastLogin: Option[String],
  readerApiPasswordConfigured: Boolean
)

final case class ProfileModificationRequest(
  currentPassword: String,
  newPassword: Option[String] = None,
  email: Option[String] = None,
  newApiKey: Option[Boolean] = None,
  generateReaderApiPassword: Option[Boolean] = None,
  clearReaderApiPassword: Option[Boolean] = None
)

final case class ProfileSaveResponse(readerApiPassword: Option[String] = None)


final case class AdminSaveUserRequest(
  id: Option[String],
  name: String,
  email: Option[String],
  password: Option[String],
  enabled: Option[Boolean],
  admin: Option[Boolean],
  fullName: Option[Option[String]] = None,
  expirePassword: Option[Boolean] = None
)

final case class AdminMetricsSnapshot(users: Long, feeds: Long)

final case class RegistrationRequest(name: String, password: String, email: String)

final case class Subscription(
  id: Option[String],
  name: Option[String],
  feedUrl: Option[String],
  message: Option[String],
  errorCount: Option[Int],
  lastRefresh: Option[String],
  lastForceRefresh: Option[String],
  unread: Option[Int],
  categoryId: Option[String],
  position: Option[Int],
  filter: Option[String]
)

final case class Category(
  id: String,
  name: String,
  expanded: Boolean,
  position: Option[Int],
  parentId: Option[String],
  parentName: Option[String],
  children: List[Category],
  feeds: List[Subscription]
)

final case class UnreadCount(id: String, unreadCount: Int)

final case class Entry(
  id: String,
  guid: Option[String],
  title: Option[String],
  url: Option[String],
  read: Boolean,
  starred: Boolean,
  published: Option[Long],
  updated: Option[Long],
  tags: List[String],
  content: Option[String],
  author: Option[String],
  feedName: Option[String],
  feedUrl: Option[String],
  feedId: Option[String],
  iconUrl: Option[String]
)

final case class Entries(
  name: Option[String],
  feedLink: Option[String],
  message: Option[String],
  errorCount: Option[Int],
  offset: Int,
  limit: Int,
  hasMore: Boolean,
  timestamp: Long,
  ignoredReadStatus: Boolean,
  entries: List[Entry]
)

final case class AddCategoryRequest(name: String, parentId: Option[String])

final case class CategoryModificationRequest(
  id: String,
  name: Option[String],
  parentId: Option[String],
  position: Option[Int]
)

final case class CollapseRequest(id: String, collapse: Boolean)

final case class MarkRequest(
  id: String,
  read: Option[Boolean],
  olderThan: Option[Long],
  insertedBefore: Option[Long],
  keywords: Option[String],
  excludedSubscriptions: Option[List[String]]
)

final case class EntryMarkItem(id: String, read: Boolean)

final case class MultipleMarkRequest(requests: List[EntryMarkItem])

final case class StarRequest(id: String, feedId: String, starred: Boolean)

final case class TagRequest(entryId: String, tags: List[String])

final case class IdRequest(id: String)

final case class FeedInfoRequest(url: String)

final case class FeedInfo(url: String, title: Option[String])

final case class UiEventsTokenResponse(token: String, expiresInSeconds: Int)

final case class SubscribeRequest(title: String, url: String, categoryId: Option[String])

final case class FeedModificationRequest(
    id: String,
    name: Option[String],
    categoryId: Option[String],
    position: Option[Int],
    filter: Option[Option[String]],
    pushNotificationsEnabled: Option[Boolean],
    autoMarkAsReadAfterDays: Option[Int],
    url: Option[String]
)

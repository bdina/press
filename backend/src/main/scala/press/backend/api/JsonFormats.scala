package press.backend.api

import org.apache.pekko.http.scaladsl.marshallers.sprayjson.SprayJsonSupport
import press.backend.api.dto.*
import spray.json.DefaultJsonProtocol
import spray.json.DeserializationException
import spray.json.JsArray
import spray.json.JsBoolean
import spray.json.JsNull
import spray.json.JsNumber
import spray.json.JsObject
import spray.json.JsString
import spray.json.JsValue
import spray.json.RootJsonFormat

object JsonFormats extends SprayJsonSupport, DefaultJsonProtocol:
  given RootJsonFormat[ApiError] with
    def read(json: JsValue): ApiError =
      val o = json.asJsObject.fields
      val error = o.get("error").collect { case JsString(s) => s }.getOrElse(
        throw DeserializationException("error required")
      )
      val code = o.get("code") match
        case Some(JsString(s)) => Some(s)
        case _ => None
      ApiError(error, code)

    def write(a: ApiError): JsValue =
      JsObject(
        "error" -> JsString(a.error),
        "code" -> a.code.map(JsString(_)).getOrElse(JsNull)
      )
  given RootJsonFormat[InitialSetupRequest] with
    def read(json: JsValue): InitialSetupRequest =
      val o = json.asJsObject.fields
      InitialSetupRequest(
        name = requiredStringField(o, "name"),
        password = requiredStringField(o, "password"),
        email = requiredStringField(o, "email")
      )

    def write(r: InitialSetupRequest): JsValue =
      JsObject(
        "name" -> JsString(r.name),
        "password" -> JsString(r.password),
        "email" -> JsString(r.email)
      )

  given RootJsonFormat[RegistrationRequest] with
    def read(json: JsValue): RegistrationRequest =
      val o = json.asJsObject.fields
      RegistrationRequest(
        name = requiredStringField(o, "name"),
        password = requiredStringField(o, "password"),
        email = requiredStringField(o, "email")
      )

    def write(r: RegistrationRequest): JsValue =
      JsObject(
        "name" -> JsString(r.name),
        "password" -> JsString(r.password),
        "email" -> JsString(r.email)
      )

  given RootJsonFormat[SharingSettings] with
    def read(json: JsValue): SharingSettings =
      val o = json.asJsObject.fields
      SharingSettings(
        email = requiredBooleanField(o, "email"),
        gmail = requiredBooleanField(o, "gmail"),
        facebook = requiredBooleanField(o, "facebook"),
        twitter = requiredBooleanField(o, "twitter"),
        tumblr = requiredBooleanField(o, "tumblr"),
        pocket = requiredBooleanField(o, "pocket"),
        instapaper = requiredBooleanField(o, "instapaper"),
        buffer = requiredBooleanField(o, "buffer")
      )

    def write(s: SharingSettings): JsValue =
      JsObject(
        "email" -> JsBoolean(s.email),
        "gmail" -> JsBoolean(s.gmail),
        "facebook" -> JsBoolean(s.facebook),
        "twitter" -> JsBoolean(s.twitter),
        "tumblr" -> JsBoolean(s.tumblr),
        "pocket" -> JsBoolean(s.pocket),
        "instapaper" -> JsBoolean(s.instapaper),
        "buffer" -> JsBoolean(s.buffer)
      )

  given RootJsonFormat[Settings] with
    def read(json: JsValue): Settings =
      val d = Settings.defaultStored
      val o = json.asJsObject.fields
      def str(k: String, defv: String) =
        o.get(k).collect { case JsString(s) => s }.getOrElse(defv)
      def strOpt(k: String, fallback: Option[String]) =
        o.get(k) match
          case None => fallback
          case Some(JsNull) => None
          case Some(JsString(s)) => Some(s).filter(_.nonEmpty)
          case _ => fallback
      def intOpt(k: String, fallback: Option[Int]) =
        o.get(k) match
          case None => fallback
          case Some(JsNull) => None
          case Some(JsNumber(n)) if n.isValidInt => Some(n.intValue)
          case _ => fallback
      def bool(k: String, defv: Boolean) =
        o.get(k).collect { case JsBoolean(b) => b }.getOrElse(defv)
      def int(k: String, fallback: Int) =
        o.get(k).collect { case JsNumber(n) if n.isValidInt => n.intValue }.getOrElse(fallback)
      val sharing = o.get("sharingSettings") match
        case Some(js) => js.convertTo[SharingSettings]
        case None => d.sharingSettings
      d.copy(
        readingMode = str("readingMode", d.readingMode),
        readingOrder = str("readingOrder", d.readingOrder),
        showRead = bool("showRead", d.showRead),
        previewAutoReadDelaySeconds =
          int("previewAutoReadDelaySeconds", d.previewAutoReadDelaySeconds),
        previewMaxChars = int("previewMaxChars", d.previewMaxChars),
        previewIncludeImages = bool("previewIncludeImages", d.previewIncludeImages),
        sharingSettings = sharing,
        scrollMarks = bool("scrollMarks", d.scrollMarks),
        customCss = strOpt("customCss", d.customCss),
        customJs = strOpt("customJs", d.customJs),
        language = strOpt("language", d.language),
        scrollSpeed = intOpt("scrollSpeed", d.scrollSpeed),
        scrollMode = strOpt("scrollMode", d.scrollMode),
        entriesToKeepOnTopWhenScrolling =
          intOpt("entriesToKeepOnTopWhenScrolling", d.entriesToKeepOnTopWhenScrolling),
        starIconDisplayMode = strOpt("starIconDisplayMode", d.starIconDisplayMode),
        externalLinkIconDisplayMode =
          strOpt("externalLinkIconDisplayMode", d.externalLinkIconDisplayMode),
        markAllAsReadConfirmation = bool("markAllAsReadConfirmation", d.markAllAsReadConfirmation),
        markAllAsReadNavigateToNextUnread =
          bool("markAllAsReadNavigateToNextUnread", d.markAllAsReadNavigateToNextUnread),
        customContextMenu = bool("customContextMenu", d.customContextMenu),
        mobileFooter = bool("mobileFooter", d.mobileFooter),
        unreadCountTitle = bool("unreadCountTitle", d.unreadCountTitle),
        unreadCountFavicon = bool("unreadCountFavicon", d.unreadCountFavicon),
        disablePullToRefresh = bool("disablePullToRefresh", d.disablePullToRefresh),
        primaryColor = strOpt("primaryColor", d.primaryColor),
        treeRootLabel = strOpt("treeRootLabel", d.treeRootLabel)
      )

    def write(s: Settings): JsValue =
      val sh = summon[RootJsonFormat[SharingSettings]]
      JsObject(
        "readingMode" -> JsString(s.readingMode),
        "readingOrder" -> JsString(s.readingOrder),
        "showRead" -> JsBoolean(s.showRead),
        "previewAutoReadDelaySeconds" -> JsNumber(s.previewAutoReadDelaySeconds),
        "previewMaxChars" -> JsNumber(s.previewMaxChars),
        "previewIncludeImages" -> JsBoolean(s.previewIncludeImages),
        "sharingSettings" -> sh.write(s.sharingSettings),
        "scrollMarks" -> JsBoolean(s.scrollMarks),
        "customCss" -> s.customCss.map(JsString(_)).getOrElse(JsNull),
        "customJs" -> s.customJs.map(JsString(_)).getOrElse(JsNull),
        "language" -> s.language.map(JsString(_)).getOrElse(JsNull),
        "scrollSpeed" -> s.scrollSpeed.map(JsNumber(_)).getOrElse(JsNull),
        "scrollMode" -> s.scrollMode.map(JsString(_)).getOrElse(JsNull),
        "entriesToKeepOnTopWhenScrolling" ->
          s.entriesToKeepOnTopWhenScrolling.map(JsNumber(_)).getOrElse(JsNull),
        "starIconDisplayMode" -> s.starIconDisplayMode.map(JsString(_)).getOrElse(JsNull),
        "externalLinkIconDisplayMode" ->
          s.externalLinkIconDisplayMode.map(JsString(_)).getOrElse(JsNull),
        "markAllAsReadConfirmation" -> JsBoolean(s.markAllAsReadConfirmation),
        "markAllAsReadNavigateToNextUnread" -> JsBoolean(s.markAllAsReadNavigateToNextUnread),
        "customContextMenu" -> JsBoolean(s.customContextMenu),
        "mobileFooter" -> JsBoolean(s.mobileFooter),
        "unreadCountTitle" -> JsBoolean(s.unreadCountTitle),
        "unreadCountFavicon" -> JsBoolean(s.unreadCountFavicon),
        "disablePullToRefresh" -> JsBoolean(s.disablePullToRefresh),
        "primaryColor" -> s.primaryColor.map(JsString(_)).getOrElse(JsNull),
        "treeRootLabel" -> s.treeRootLabel.map(JsString(_)).getOrElse(JsNull)
      )

  given RootJsonFormat[UserModel] with
    def read(json: JsValue): UserModel =
      val o = json.asJsObject.fields
      UserModel(
        id = requiredLongField(o, "id"),
        name = requiredStringField(o, "name"),
        fullName = optStrField(o, "fullName"),
        email = optStrField(o, "email"),
        enabled = requiredBooleanField(o, "enabled"),
        apiKey = optStrField(o, "apiKey"),
        lastForceRefresh = optStrField(o, "lastForceRefresh"),
        admin = requiredBooleanField(o, "admin"),
        passwordChangeRequired = requiredBooleanField(o, "passwordChangeRequired"),
        created = optStrField(o, "created"),
        lastLogin = optStrField(o, "lastLogin"),
        readerApiPasswordConfigured = requiredBooleanField(o, "readerApiPasswordConfigured")
      )

    def write(u: UserModel): JsValue =
      JsObject(
        "id" -> JsNumber(u.id),
        "name" -> JsString(u.name),
        "fullName" -> u.fullName.map(JsString(_)).getOrElse(JsNull),
        "email" -> u.email.map(JsString(_)).getOrElse(JsNull),
        "enabled" -> JsBoolean(u.enabled),
        "apiKey" -> u.apiKey.map(JsString(_)).getOrElse(JsNull),
        "lastForceRefresh" -> u.lastForceRefresh.map(JsString(_)).getOrElse(JsNull),
        "admin" -> JsBoolean(u.admin),
        "passwordChangeRequired" -> JsBoolean(u.passwordChangeRequired),
        "created" -> u.created.map(JsString(_)).getOrElse(JsNull),
        "lastLogin" -> u.lastLogin.map(JsString(_)).getOrElse(JsNull),
        "readerApiPasswordConfigured" -> JsBoolean(u.readerApiPasswordConfigured)
      )

  given RootJsonFormat[List[UserModel]] with
    private val um = summon[RootJsonFormat[UserModel]]
    def write(xs: List[UserModel]): JsValue =
      JsArray(xs.map(um.write).toVector)
    def read(json: JsValue): List[UserModel] =
      json match
        case JsArray(elems) => elems.toList.map(um.read)
        case _ => throw DeserializationException("Expected JSON array of users")

  given RootJsonFormat[AdminMetricsSnapshot] with
    def read(json: JsValue): AdminMetricsSnapshot =
      val o = json.asJsObject.fields
      AdminMetricsSnapshot(
        users = requiredLongField(o, "users"),
        feeds = requiredLongField(o, "feeds")
      )

    def write(m: AdminMetricsSnapshot): JsValue =
      JsObject(
        "users" -> JsNumber(m.users),
        "feeds" -> JsNumber(m.feeds)
      )

  given RootJsonFormat[AdminSaveUserRequest] with
    def read(json: JsValue): AdminSaveUserRequest =
      val o = json.asJsObject.fields
      val n = o.get("name").collect { case JsString(s) => s }.getOrElse(
        throw DeserializationException("name required")
      )
      val id = o.get("id").flatMap:
        case JsNull => None
        case JsNumber(num) if num.isValidLong => Some(num.longValue)
        case _ => None
      val email = o.get("email") match
        case None => None
        case Some(JsNull) => Some("")
        case Some(JsString(s)) => Some(s)
        case _ => None
      val password = o.get("password").flatMap:
        case JsNull => None
        case JsString(s) => Some(s)
        case _ => None
      val enabled = o.get("enabled").collect { case JsBoolean(b) => b }
      val admin = o.get("admin").collect { case JsBoolean(b) => b }
      val fullName: Option[Option[String]] = o.get("fullName") match
        case None => None
        case Some(JsNull) => Some(None)
        case Some(JsString(s)) => Some(Some(s))
        case _ => None
      val expirePassword = o.get("expirePassword") match
        case Some(JsBoolean(b)) => Some(b)
        case _ => None
      AdminSaveUserRequest(id, n, email, password, enabled, admin, fullName, expirePassword)

    def write(r: AdminSaveUserRequest): JsValue =
      val fullJson = r.fullName match
        case None => JsNull
        case Some(None) => JsNull
        case Some(Some(s)) => JsString(s)
      JsObject(
        "id" -> r.id.map(JsNumber(_)).getOrElse(JsNull),
        "name" -> JsString(r.name),
        "email" -> r.email.map(JsString(_)).getOrElse(JsNull),
        "password" -> r.password.map(JsString(_)).getOrElse(JsNull),
        "enabled" -> r.enabled.map(JsBoolean(_)).getOrElse(JsNull),
        "admin" -> r.admin.map(JsBoolean(_)).getOrElse(JsNull),
        "fullName" -> fullJson,
        "expirePassword" -> r.expirePassword.map(JsBoolean(_)).getOrElse(JsNull)
      )

  given RootJsonFormat[ProfileModificationRequest] with
    def read(json: JsValue): ProfileModificationRequest =
      val o = json.asJsObject.fields
      if o.contains("readerApiPassword") then
        throw DeserializationException(
          "readerApiPassword is no longer supported; use generateReaderApiPassword"
        )
      val cp = o.get("currentPassword").collect { case JsString(s) => s }.getOrElse(
        throw DeserializationException("currentPassword required")
      )
      val np = o.get("newPassword").flatMap {
        case JsString(s) => Some(s)
        case JsNull => None
        case _ => None
      }
      val em = o.get("email") match
        case None => None
        case Some(JsNull) => Some("")
        case Some(JsString(s)) => Some(s)
        case _ => None
      val nak = o.get("newApiKey").collect { case JsBoolean(b) => b }
      val grp = o.get("generateReaderApiPassword").collect { case JsBoolean(b) => b }
      val crap = o.get("clearReaderApiPassword").collect { case JsBoolean(b) => b }
      ProfileModificationRequest(cp, np, em, nak, grp, crap)

    def write(p: ProfileModificationRequest): JsValue =
      JsObject(
        "currentPassword" -> JsString(p.currentPassword),
        "newPassword" -> p.newPassword.map(JsString(_)).getOrElse(JsNull),
        "email" -> p.email.map(JsString(_)).getOrElse(JsNull),
        "newApiKey" -> p.newApiKey.map(JsBoolean(_)).getOrElse(JsNull),
        "generateReaderApiPassword" -> p.generateReaderApiPassword.map(JsBoolean(_)).getOrElse(JsNull),
        "clearReaderApiPassword" -> p.clearReaderApiPassword.map(JsBoolean(_)).getOrElse(JsNull)
      )

  given RootJsonFormat[ProfileSaveResponse] with
    def read(json: JsValue): ProfileSaveResponse =
      val o = json.asJsObject.fields
      ProfileSaveResponse(readerApiPassword = optStrField(o, "readerApiPassword"))

    def write(r: ProfileSaveResponse): JsValue =
      JsObject(
        "readerApiPassword" -> r.readerApiPassword.map(JsString(_)).getOrElse(JsNull)
      )

  given RootJsonFormat[ServerInfo] with
    def read(json: JsValue): ServerInfo =
      throw UnsupportedOperationException("ServerInfo is response-only")

    def write(s: ServerInfo): JsValue =
      JsObject(
        "announcement" -> s.announcement.map(JsString(_)).getOrElse(JsNull),
        "version" -> JsString(s.version),
        "gitCommit" -> s.gitCommit.map(JsString(_)).getOrElse(JsNull),
        "allowRegistrations" -> JsBoolean(s.allowRegistrations),
        "emailAddressRequired" -> JsBoolean(s.emailAddressRequired),
        "smtpEnabled" -> JsBoolean(s.smtpEnabled),
        "demoAccountEnabled" -> JsBoolean(s.demoAccountEnabled),
        "websocketEnabled" -> JsBoolean(s.websocketEnabled),
        "websocketPingInterval" -> JsNumber(s.websocketPingInterval),
        "treeReloadInterval" -> JsNumber(s.treeReloadInterval),
        "forceRefreshCooldownDuration" -> JsNumber(s.forceRefreshCooldownDuration),
        "initialSetupRequired" -> JsBoolean(s.initialSetupRequired),
        "minimumPasswordLength" -> JsNumber(s.minimumPasswordLength),
        "pushNotificationsEnabled" -> JsBoolean(s.pushNotificationsEnabled)
      )

  private def optStrField(o: Map[String, JsValue], k: String): Option[String] =
    o.get(k).flatMap:
      case JsNull => None
      case JsString(s) => Some(s)
      case _ => None

  private def requiredStringField(o: Map[String, JsValue], k: String): String =
    o.get(k).collect { case JsString(s) => s }.getOrElse(
      throw DeserializationException(s"$k required")
    )

  private def requiredBooleanField(o: Map[String, JsValue], k: String): Boolean =
    o.get(k).collect { case JsBoolean(b) => b }.getOrElse(
      throw DeserializationException(s"$k required")
    )

  private def requiredLongField(o: Map[String, JsValue], k: String): Long =
    o.get(k).collect { case JsNumber(n) if n.isValidLong => n.longValue }.getOrElse(
      throw DeserializationException(s"$k required")
    )

  private def requiredIntField(o: Map[String, JsValue], k: String): Int =
    o.get(k).collect { case JsNumber(n) if n.isValidInt => n.intValue }.getOrElse(
      throw DeserializationException(s"$k required")
    )

  private def optLongField(o: Map[String, JsValue], k: String): Option[Long] =
    o.get(k).flatMap:
      case JsNull => None
      case JsNumber(n) if n.isValidLong => Some(n.longValue)
      case _ => None

  private def optIntField(o: Map[String, JsValue], k: String): Option[Int] =
    o.get(k).flatMap:
      case JsNull => None
      case JsNumber(n) if n.isValidInt => Some(n.intValue)
      case _ => None

  private def readSubscriptionJson(json: JsValue): Subscription =
    val o = json.asJsObject.fields
    Subscription(
      id = optLongField(o, "id"),
      name = optStrField(o, "name"),
      feedUrl = optStrField(o, "feedUrl"),
      message = optStrField(o, "message"),
      errorCount = optIntField(o, "errorCount"),
      lastRefresh = optStrField(o, "lastRefresh"),
      lastForceRefresh = optStrField(o, "lastForceRefresh"),
      unread = optIntField(o, "unread"),
      categoryId = optStrField(o, "categoryId"),
      position = optIntField(o, "position"),
      filter = optStrField(o, "filter")
    )

  private def readCategoryJson(json: JsValue): Category =
    val o = json.asJsObject.fields
    val children = o.get("children") match
      case Some(JsArray(elems)) => elems.toList.map(readCategoryJson)
      case _ => Nil
    val feeds = o.get("feeds") match
      case Some(JsArray(elems)) => elems.toList.map(readSubscriptionJson)
      case _ => Nil
    Category(
      id = o.get("id").collect { case JsString(s) => s }.getOrElse(
        throw DeserializationException("category id required")
      ),
      name = o.get("name").collect { case JsString(s) => s }.getOrElse(""),
      expanded = o.get("expanded").collect { case JsBoolean(b) => b }.getOrElse(true),
      position = optIntField(o, "position"),
      parentId = optStrField(o, "parentId"),
      parentName = optStrField(o, "parentName"),
      children = children,
      feeds = feeds
    )

  given RootJsonFormat[Subscription] with
    def read(json: JsValue): Subscription =
      readSubscriptionJson(json)

    def write(s: Subscription): JsValue =
      JsObject(
        "id" -> s.id.map(JsNumber(_)).getOrElse(JsNull),
        "name" -> s.name.map(JsString(_)).getOrElse(JsNull),
        "feedUrl" -> s.feedUrl.map(JsString(_)).getOrElse(JsNull),
        "message" -> s.message.map(JsString(_)).getOrElse(JsNull),
        "errorCount" -> s.errorCount.map(JsNumber(_)).getOrElse(JsNull),
        "lastRefresh" -> s.lastRefresh.map(JsString(_)).getOrElse(JsNull),
        "lastForceRefresh" -> s.lastForceRefresh.map(JsString(_)).getOrElse(JsNull),
        "unread" -> s.unread.map(JsNumber(_)).getOrElse(JsNull),
        "categoryId" -> s.categoryId.map(JsString(_)).getOrElse(JsNull),
        "position" -> s.position.map(JsNumber(_)).getOrElse(JsNull),
        "filter" -> s.filter.map(JsString(_)).getOrElse(JsNull)
      )

  given RootJsonFormat[Category] with
    private val subFmt = summon[RootJsonFormat[Subscription]]

    def read(json: JsValue): Category =
      readCategoryJson(json)

    def write(c: Category): JsValue =
      JsObject(
        "id" -> JsString(c.id),
        "name" -> JsString(c.name),
        "expanded" -> JsBoolean(c.expanded),
        "position" -> c.position.map(JsNumber(_)).getOrElse(JsNull),
        "parentId" -> c.parentId.map(JsString(_)).getOrElse(JsNull),
        "parentName" -> c.parentName.map(JsString(_)).getOrElse(JsNull),
        "children" -> JsArray(c.children.map(write).toVector),
        "feeds" -> JsArray(c.feeds.map(subFmt.write).toVector)
      )

  given RootJsonFormat[UnreadCount] with
    def read(json: JsValue): UnreadCount =
      val o = json.asJsObject.fields
      UnreadCount(
        id = requiredLongField(o, "id"),
        unreadCount = requiredIntField(o, "unreadCount")
      )

    def write(u: UnreadCount): JsValue =
      JsObject(
        "id" -> JsNumber(u.id),
        "unreadCount" -> JsNumber(u.unreadCount)
      )

  private def readEntryJson(json: JsValue): Entry =
    val o = json.asJsObject.fields
    val tags = o.get("tags") match
      case Some(JsArray(elems)) =>
        elems.toList.flatMap:
          case JsString(s) => Some(s)
          case _ => None
      case _ => Nil
    Entry(
      id = o.get("id").collect { case JsString(s) => s }.getOrElse(
        throw DeserializationException("entry id required")
      ),
      guid = optStrField(o, "guid"),
      title = optStrField(o, "title"),
      url = optStrField(o, "url"),
      read = o.get("read").collect { case JsBoolean(b) => b }.getOrElse(false),
      starred = o.get("starred").collect { case JsBoolean(b) => b }.getOrElse(false),
      published = optLongField(o, "published"),
      updated = optLongField(o, "updated"),
      tags = tags,
      content = optStrField(o, "content"),
      author = optStrField(o, "author"),
      feedName = optStrField(o, "feedName"),
      feedUrl = optStrField(o, "feedUrl"),
      feedId = optLongField(o, "feedId"),
      iconUrl = optStrField(o, "iconUrl")
    )

  private def readEntriesJson(json: JsValue): Entries =
    val o = json.asJsObject.fields
    val ent = o.get("entries") match
      case Some(JsArray(elems)) => elems.toList.map(readEntryJson)
      case _ => Nil
    Entries(
      name = optStrField(o, "name"),
      feedLink = optStrField(o, "feedLink"),
      message = optStrField(o, "message"),
      errorCount = optIntField(o, "errorCount"),
      offset = o.get("offset").collect { case JsNumber(n) if n.isValidInt => n.intValue }.getOrElse(0),
      limit = o.get("limit").collect { case JsNumber(n) if n.isValidInt => n.intValue }.getOrElse(0),
      hasMore = o.get("hasMore").collect { case JsBoolean(b) => b }.getOrElse(false),
      timestamp =
        o.get("timestamp").collect { case JsNumber(n) if n.isValidLong => n.longValue }.getOrElse(0L),
      ignoredReadStatus =
        o.get("ignoredReadStatus").collect { case JsBoolean(b) => b }.getOrElse(false),
      entries = ent
    )

  given RootJsonFormat[Entry] with
    def read(json: JsValue): Entry =
      readEntryJson(json)

    def write(e: Entry): JsValue =
      JsObject(
        "id" -> JsString(e.id),
        "guid" -> e.guid.map(JsString(_)).getOrElse(JsNull),
        "title" -> e.title.map(JsString(_)).getOrElse(JsNull),
        "url" -> e.url.map(JsString(_)).getOrElse(JsNull),
        "read" -> JsBoolean(e.read),
        "starred" -> JsBoolean(e.starred),
        "published" -> e.published.map(JsNumber(_)).getOrElse(JsNull),
        "updated" -> e.updated.map(JsNumber(_)).getOrElse(JsNull),
        "tags" -> JsArray(e.tags.map(JsString(_)).toVector),
        "content" -> e.content.map(JsString(_)).getOrElse(JsNull),
        "author" -> e.author.map(JsString(_)).getOrElse(JsNull),
        "feedName" -> e.feedName.map(JsString(_)).getOrElse(JsNull),
        "feedUrl" -> e.feedUrl.map(JsString(_)).getOrElse(JsNull),
        "feedId" -> e.feedId.map(JsNumber(_)).getOrElse(JsNull),
        "iconUrl" -> e.iconUrl.map(JsString(_)).getOrElse(JsNull)
      )

  given RootJsonFormat[Entries] with
    def read(json: JsValue): Entries =
      readEntriesJson(json)

    def write(e: Entries): JsValue =
      val entFmt = summon[RootJsonFormat[Entry]]
      JsObject(
        "name" -> e.name.map(JsString(_)).getOrElse(JsNull),
        "feedLink" -> e.feedLink.map(JsString(_)).getOrElse(JsNull),
        "message" -> e.message.map(JsString(_)).getOrElse(JsNull),
        "errorCount" -> e.errorCount.map(JsNumber(_)).getOrElse(JsNull),
        "offset" -> JsNumber(e.offset),
        "limit" -> JsNumber(e.limit),
        "hasMore" -> JsBoolean(e.hasMore),
        "timestamp" -> JsNumber(e.timestamp),
        "ignoredReadStatus" -> JsBoolean(e.ignoredReadStatus),
        "entries" -> JsArray(e.entries.map(entFmt.write).toVector)
      )

  given RootJsonFormat[AddCategoryRequest] with
    def read(json: JsValue): AddCategoryRequest =
      val o = json.asJsObject.fields
      AddCategoryRequest(
        name = requiredStringField(o, "name"),
        parentId = optStrField(o, "parentId")
      )

    def write(r: AddCategoryRequest): JsValue =
      JsObject(
        "name" -> JsString(r.name),
        "parentId" -> r.parentId.map(JsString(_)).getOrElse(JsNull)
      )

  given RootJsonFormat[CategoryModificationRequest] with
    def read(json: JsValue): CategoryModificationRequest =
      val o = json.asJsObject.fields
      CategoryModificationRequest(
        id = requiredLongField(o, "id"),
        name = optStrField(o, "name"),
        parentId = optStrField(o, "parentId"),
        position = optIntField(o, "position")
      )

    def write(r: CategoryModificationRequest): JsValue =
      JsObject(
        "id" -> JsNumber(r.id),
        "name" -> r.name.map(JsString(_)).getOrElse(JsNull),
        "parentId" -> r.parentId.map(JsString(_)).getOrElse(JsNull),
        "position" -> r.position.map(JsNumber(_)).getOrElse(JsNull)
      )

  given RootJsonFormat[CollapseRequest] with
    def read(json: JsValue): CollapseRequest =
      val o = json.asJsObject.fields
      CollapseRequest(
        id = requiredLongField(o, "id"),
        collapse = requiredBooleanField(o, "collapse")
      )

    def write(r: CollapseRequest): JsValue =
      JsObject(
        "id" -> JsNumber(r.id),
        "collapse" -> JsBoolean(r.collapse)
      )

  given RootJsonFormat[EntryMarkItem] with
    def read(json: JsValue): EntryMarkItem =
      val o = json.asJsObject.fields
      EntryMarkItem(
        id = requiredStringField(o, "id"),
        read = requiredBooleanField(o, "read")
      )

    def write(r: EntryMarkItem): JsValue =
      JsObject(
        "id" -> JsString(r.id),
        "read" -> JsBoolean(r.read)
      )

  given RootJsonFormat[MultipleMarkRequest] with
    def read(json: JsValue): MultipleMarkRequest =
      val o = json.asJsObject.fields
      val requests =
        o.get("requests") match
          case Some(JsArray(elems)) => elems.toList.map(_.convertTo[EntryMarkItem])
          case _ => throw DeserializationException("requests required")
      MultipleMarkRequest(requests)

    def write(r: MultipleMarkRequest): JsValue =
      val itemFormat = summon[RootJsonFormat[EntryMarkItem]]
      JsObject(
        "requests" -> JsArray(r.requests.map(itemFormat.write).toVector)
      )

  given RootJsonFormat[StarRequest] with
    def read(json: JsValue): StarRequest =
      val o = json.asJsObject.fields
      StarRequest(
        id = requiredStringField(o, "id"),
        feedId = requiredLongField(o, "feedId"),
        starred = requiredBooleanField(o, "starred")
      )

    def write(r: StarRequest): JsValue =
      JsObject(
        "id" -> JsString(r.id),
        "feedId" -> JsNumber(r.feedId),
        "starred" -> JsBoolean(r.starred)
      )

  given RootJsonFormat[TagRequest] with
    def read(json: JsValue): TagRequest =
      val o = json.asJsObject.fields
      val tags =
        o.get("tags") match
          case Some(JsArray(elems)) =>
            elems.toList.map:
              case JsString(tag) => tag
              case _ => throw DeserializationException("tags must contain only strings")
          case _ => throw DeserializationException("tags required")
      TagRequest(
        entryId = requiredStringField(o, "entryId"),
        tags = tags
      )

    def write(r: TagRequest): JsValue =
      JsObject(
        "entryId" -> JsString(r.entryId),
        "tags" -> JsArray(r.tags.map(JsString(_)).toVector)
      )

  given RootJsonFormat[MarkRequest] with
    def read(json: JsValue): MarkRequest =
      val o = json.asJsObject.fields
      val id = o.get("id").collect { case JsString(s) => s }.getOrElse(
        throw DeserializationException("id required")
      )
      val readOpt = o.get("read").flatMap:
        case JsBoolean(b) => Some(b)
        case JsNull => None
        case _ => None
      val olderThan = o.get("olderThan").collect { case JsNumber(n) if n.isValidLong => n.longValue }
      val insertedBefore = o.get("insertedBefore").collect { case JsNumber(n) if n.isValidLong => n.longValue }
      val keywords = o.get("keywords").collect { case JsString(s) => s }
      val excl = o.get("excludedSubscriptions").collect:
        case JsArray(elems) =>
          elems.toList.flatMap:
            case JsNumber(n) if n.isValidLong => Some(n.longValue)
            case _ => None
      MarkRequest(id, readOpt, olderThan, insertedBefore, keywords, excl)

    def write(m: MarkRequest): JsValue =
      JsObject(
        "id" -> JsString(m.id),
        "read" -> m.read.map(JsBoolean(_)).getOrElse(JsNull),
        "olderThan" -> m.olderThan.map(JsNumber(_)).getOrElse(JsNull),
        "insertedBefore" -> m.insertedBefore.map(JsNumber(_)).getOrElse(JsNull),
        "keywords" -> m.keywords.map(JsString(_)).getOrElse(JsNull),
        "excludedSubscriptions" -> m.excludedSubscriptions
          .map(xs => JsArray(xs.map(JsNumber(_)).toVector))
          .getOrElse(JsNull)
      )

  given RootJsonFormat[IdRequest] with
    def read(json: JsValue): IdRequest =
      val o = json.asJsObject.fields
      IdRequest(requiredLongField(o, "id"))

    def write(r: IdRequest): JsValue =
      JsObject("id" -> JsNumber(r.id))

  given RootJsonFormat[FeedInfoRequest] with
    def read(json: JsValue): FeedInfoRequest =
      val o = json.asJsObject.fields
      FeedInfoRequest(requiredStringField(o, "url"))

    def write(r: FeedInfoRequest): JsValue =
      JsObject("url" -> JsString(r.url))

  given RootJsonFormat[FeedInfo] with
    def read(json: JsValue): FeedInfo =
      val o = json.asJsObject.fields
      FeedInfo(
        url = requiredStringField(o, "url"),
        title = optStrField(o, "title")
      )

    def write(r: FeedInfo): JsValue =
      JsObject(
        "url" -> JsString(r.url),
        "title" -> r.title.map(JsString(_)).getOrElse(JsNull)
      )

  given RootJsonFormat[UiEventsTokenResponse] with
    def read(json: JsValue): UiEventsTokenResponse =
      val o = json.asJsObject.fields
      UiEventsTokenResponse(
        token = requiredStringField(o, "token"),
        expiresInSeconds = requiredIntField(o, "expiresInSeconds")
      )

    def write(r: UiEventsTokenResponse): JsValue =
      JsObject(
        "token" -> JsString(r.token),
        "expiresInSeconds" -> JsNumber(r.expiresInSeconds)
      )

  given RootJsonFormat[SubscribeRequest] with
    def read(json: JsValue): SubscribeRequest =
      val o = json.asJsObject.fields
      SubscribeRequest(
        title = requiredStringField(o, "title"),
        url = requiredStringField(o, "url"),
        categoryId = optStrField(o, "categoryId")
      )

    def write(r: SubscribeRequest): JsValue =
      JsObject(
        "title" -> JsString(r.title),
        "url" -> JsString(r.url),
        "categoryId" -> r.categoryId.map(JsString(_)).getOrElse(JsNull)
      )

  given RootJsonFormat[FeedModificationRequest] with
    def read(json: JsValue): FeedModificationRequest =
      val o = json.asJsObject.fields
      val id = o.get("id").collect { case JsNumber(n) if n.isValidLong => n.longValue }.getOrElse(
        throw DeserializationException("id required")
      )
      def strOpt(k: String) =
        o.get(k).flatMap:
          case JsNull => None
          case JsString(s) => Some(s)
          case _ => None
      def intOpt(k: String) =
        o.get(k).flatMap:
          case JsNull => None
          case JsNumber(n) if n.isValidInt => Some(n.intValue)
          case _ => None
      def boolOpt(k: String) =
        o.get(k).flatMap:
          case JsNull => None
          case JsBoolean(b) => Some(b)
          case _ => None
      val filterField = o.get("filter") match
        case None => None
        case Some(JsNull) => Some(None)
        case Some(JsString(s)) => Some(Some(s))
        case _ => throw DeserializationException("filter must be string or null")
      FeedModificationRequest(
        id,
        strOpt("name"),
        strOpt("categoryId"),
        intOpt("position"),
        filterField,
        boolOpt("pushNotificationsEnabled"),
        intOpt("autoMarkAsReadAfterDays"),
        strOpt("url")
      )

    def write(m: FeedModificationRequest): JsValue =
      val filterJson = m.filter match
        case None => JsNull
        case Some(None) => JsNull
        case Some(Some(s)) => JsString(s)
      JsObject(
        "id" -> JsNumber(m.id),
        "name" -> m.name.map(JsString(_)).getOrElse(JsNull),
        "categoryId" -> m.categoryId.map(JsString(_)).getOrElse(JsNull),
        "position" -> m.position.map(JsNumber(_)).getOrElse(JsNull),
        "filter" -> filterJson,
        "pushNotificationsEnabled" ->
          m.pushNotificationsEnabled.map(JsBoolean(_)).getOrElse(JsNull),
        "autoMarkAsReadAfterDays" ->
          m.autoMarkAsReadAfterDays.map(JsNumber(_)).getOrElse(JsNull),
        "url" -> m.url.map(JsString(_)).getOrElse(JsNull)
      )

  given unreadCountsListJsonFormat: RootJsonFormat[List[UnreadCount]] with
    private val ucFmt = summon[RootJsonFormat[UnreadCount]]

    def write(xs: List[UnreadCount]): JsValue =
      JsArray(xs.map(ucFmt.write).toVector)

    def read(json: JsValue): List[UnreadCount] =
      json match
        case JsArray(elems) => elems.toList.map(ucFmt.read)
        case _ => throw DeserializationException("array of UnreadCount expected")

  given RootJsonFormat[Long] with
    def write(n: Long): JsValue = JsNumber(n)

    def read(json: JsValue): Long =
      json match
        case JsNumber(n) if n.isValidLong => n.longValue
        case _ => throw DeserializationException("Long expected")

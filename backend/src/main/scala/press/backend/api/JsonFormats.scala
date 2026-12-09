package press.backend.api

import org.apache.pekko.http.scaladsl.marshallers.sprayjson.SprayJsonSupport
import press.backend.api.dto.*
import press.backend.repository.jdbc.ResourceId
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

import java.util.UUID

object JsonFormats extends SprayJsonSupport, DefaultJsonProtocol:
  private def jsStr(v: Option[String]): JsValue = v.map(JsString(_)).getOrElse(JsNull)
  private def jsInt(v: Option[Int]): JsValue = v.map(JsNumber(_)).getOrElse(JsNull)
  private def jsLong(v: Option[Long]): JsValue = v.map(JsNumber(_)).getOrElse(JsNull)
  private def jsBool(v: Option[Boolean]): JsValue = v.map(JsBoolean(_)).getOrElse(JsNull)
  private def jsTriStr(v: Option[Option[String]]): JsValue = jsStr(v.flatten)

  private def optStrField(o: Map[String, JsValue], k: String): Option[String] =
    o.get(k).collect { case JsString(s) => s }

  private def optLongField(o: Map[String, JsValue], k: String): Option[Long] =
    o.get(k).collect { case JsNumber(n) if n.isValidLong => n.longValue }

  private def optIntField(o: Map[String, JsValue], k: String): Option[Int] =
    o.get(k).collect { case JsNumber(n) if n.isValidInt => n.intValue }

  private def optBoolField(o: Map[String, JsValue], k: String): Option[Boolean] =
    o.get(k).collect { case JsBoolean(b) => b }

  private def nullableClearableStrField(o: Map[String, JsValue], k: String): Option[String] =
    o.get(k) match
      case Some(JsNull) => Some("")
      case Some(JsString(s)) => Some(s)
      case _ => None

  private def triStateStrField(
      o: Map[String, JsValue],
      k: String,
      strictTypeError: Option[String] = None
  ): Option[Option[String]] =
    o.get(k) match
      case None => None
      case Some(JsNull) => Some(None)
      case Some(JsString(s)) => Some(Some(s))
      case _ =>
        strictTypeError.foreach(msg => throw DeserializationException(msg))
        None

  private def strFieldOr(o: Map[String, JsValue], k: String, default: String): String =
    optStrField(o, k).getOrElse(default)

  private def boolFieldOr(o: Map[String, JsValue], k: String, default: Boolean): Boolean =
    optBoolField(o, k).getOrElse(default)

  private def intFieldOr(o: Map[String, JsValue], k: String, default: Int): Int =
    optIntField(o, k).getOrElse(default)

  private def longFieldOr(o: Map[String, JsValue], k: String, default: Long): Long =
    optLongField(o, k).getOrElse(default)

  private def nonEmptyStrFallback(
      o: Map[String, JsValue],
      k: String,
      fallback: Option[String]
  ): Option[String] =
    o.get(k) match
      case None => fallback
      case Some(JsNull) => None
      case Some(JsString(s)) => Some(s).filter(_.nonEmpty)
      case _ => fallback

  private def intOptFallback(
      o: Map[String, JsValue],
      k: String,
      fallback: Option[Int]
  ): Option[Int] =
    o.get(k) match
      case None => fallback
      case Some(JsNull) => None
      case Some(JsNumber(n)) if n.isValidInt => Some(n.intValue)
      case _ => fallback

  private def requiredStringField(
      o: Map[String, JsValue],
      k: String,
      errMsg: Option[String] = None
  ): String =
    optStrField(o, k).getOrElse(throw DeserializationException(errMsg.getOrElse(s"$k required")))

  private def requiredBooleanField(o: Map[String, JsValue], k: String): Boolean =
    optBoolField(o, k).getOrElse(throw DeserializationException(s"$k required"))

  private def requiredLongField(o: Map[String, JsValue], k: String): Long =
    optLongField(o, k).getOrElse(throw DeserializationException(s"$k required"))

  private def requiredIntField(o: Map[String, JsValue], k: String): Int =
    optIntField(o, k).getOrElse(throw DeserializationException(s"$k required"))

  private def listFormat[A](errMsg: String)(using elemFmt: RootJsonFormat[A]): RootJsonFormat[List[A]] =
    new RootJsonFormat[List[A]]:
      def write(xs: List[A]): JsValue = JsArray(xs.map(elemFmt.write).toVector)
      def read(json: JsValue): List[A] =
        json match
          case JsArray(elems) => elems.toList.map(elemFmt.read)
          case _ => throw DeserializationException(errMsg)

  given RootJsonFormat[ApiError] with
    def read(json: JsValue): ApiError =
      val o = json.asJsObject.fields
      ApiError(
        error = requiredStringField(o, "error"),
        code = optStrField(o, "code")
      )

    def write(a: ApiError): JsValue =
      JsObject(
        "error" -> JsString(a.error),
        "code" -> jsStr(a.code)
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
      val sharing = o.get("sharingSettings").map(_.convertTo[SharingSettings]).getOrElse(d.sharingSettings)
      d.copy(
        readingMode = strFieldOr(o, "readingMode", d.readingMode),
        readingOrder = strFieldOr(o, "readingOrder", d.readingOrder),
        showRead = boolFieldOr(o, "showRead", d.showRead),
        previewAutoReadDelaySeconds = intFieldOr(o, "previewAutoReadDelaySeconds", d.previewAutoReadDelaySeconds),
        previewMaxChars = intFieldOr(o, "previewMaxChars", d.previewMaxChars),
        previewIncludeImages = boolFieldOr(o, "previewIncludeImages", d.previewIncludeImages),
        sharingSettings = sharing,
        scrollMarks = boolFieldOr(o, "scrollMarks", d.scrollMarks),
        customCss = nonEmptyStrFallback(o, "customCss", d.customCss),
        customJs = nonEmptyStrFallback(o, "customJs", d.customJs),
        language = nonEmptyStrFallback(o, "language", d.language),
        scrollSpeed = intOptFallback(o, "scrollSpeed", d.scrollSpeed),
        scrollMode = nonEmptyStrFallback(o, "scrollMode", d.scrollMode),
        entriesToKeepOnTopWhenScrolling =
          intOptFallback(o, "entriesToKeepOnTopWhenScrolling", d.entriesToKeepOnTopWhenScrolling),
        starIconDisplayMode = nonEmptyStrFallback(o, "starIconDisplayMode", d.starIconDisplayMode),
        externalLinkIconDisplayMode =
          nonEmptyStrFallback(o, "externalLinkIconDisplayMode", d.externalLinkIconDisplayMode),
        markAllAsReadConfirmation = boolFieldOr(o, "markAllAsReadConfirmation", d.markAllAsReadConfirmation),
        markAllAsReadNavigateToNextUnread =
          boolFieldOr(o, "markAllAsReadNavigateToNextUnread", d.markAllAsReadNavigateToNextUnread),
        customContextMenu = boolFieldOr(o, "customContextMenu", d.customContextMenu),
        mobileFooter = boolFieldOr(o, "mobileFooter", d.mobileFooter),
        unreadCountTitle = boolFieldOr(o, "unreadCountTitle", d.unreadCountTitle),
        unreadCountFavicon = boolFieldOr(o, "unreadCountFavicon", d.unreadCountFavicon),
        disablePullToRefresh = boolFieldOr(o, "disablePullToRefresh", d.disablePullToRefresh),
        primaryColor = nonEmptyStrFallback(o, "primaryColor", d.primaryColor),
        treeRootLabel = nonEmptyStrFallback(o, "treeRootLabel", d.treeRootLabel)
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
        "customCss" -> jsStr(s.customCss),
        "customJs" -> jsStr(s.customJs),
        "language" -> jsStr(s.language),
        "scrollSpeed" -> jsInt(s.scrollSpeed),
        "scrollMode" -> jsStr(s.scrollMode),
        "entriesToKeepOnTopWhenScrolling" -> jsInt(s.entriesToKeepOnTopWhenScrolling),
        "starIconDisplayMode" -> jsStr(s.starIconDisplayMode),
        "externalLinkIconDisplayMode" -> jsStr(s.externalLinkIconDisplayMode),
        "markAllAsReadConfirmation" -> JsBoolean(s.markAllAsReadConfirmation),
        "markAllAsReadNavigateToNextUnread" -> JsBoolean(s.markAllAsReadNavigateToNextUnread),
        "customContextMenu" -> JsBoolean(s.customContextMenu),
        "mobileFooter" -> JsBoolean(s.mobileFooter),
        "unreadCountTitle" -> JsBoolean(s.unreadCountTitle),
        "unreadCountFavicon" -> JsBoolean(s.unreadCountFavicon),
        "disablePullToRefresh" -> JsBoolean(s.disablePullToRefresh),
        "primaryColor" -> jsStr(s.primaryColor),
        "treeRootLabel" -> jsStr(s.treeRootLabel)
      )

  given RootJsonFormat[UserModel] with
    def read(json: JsValue): UserModel =
      val o = json.asJsObject.fields
      UserModel(
        id = requiredStringField(o, "id"),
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
        "id" -> JsString(u.id),
        "name" -> JsString(u.name),
        "fullName" -> jsStr(u.fullName),
        "email" -> jsStr(u.email),
        "enabled" -> JsBoolean(u.enabled),
        "apiKey" -> jsStr(u.apiKey),
        "lastForceRefresh" -> jsStr(u.lastForceRefresh),
        "admin" -> JsBoolean(u.admin),
        "passwordChangeRequired" -> JsBoolean(u.passwordChangeRequired),
        "created" -> jsStr(u.created),
        "lastLogin" -> jsStr(u.lastLogin),
        "readerApiPasswordConfigured" -> JsBoolean(u.readerApiPasswordConfigured)
      )

  given RootJsonFormat[List[UserModel]] = listFormat[UserModel]("Expected JSON array of users")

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
      AdminSaveUserRequest(
        id = optStrField(o, "id"),
        name = requiredStringField(o, "name"),
        email = nullableClearableStrField(o, "email"),
        password = optStrField(o, "password"),
        enabled = optBoolField(o, "enabled"),
        admin = optBoolField(o, "admin"),
        fullName = triStateStrField(o, "fullName"),
        expirePassword = optBoolField(o, "expirePassword")
      )

    def write(r: AdminSaveUserRequest): JsValue =
      JsObject(
        "id" -> jsStr(r.id),
        "name" -> JsString(r.name),
        "email" -> jsStr(r.email),
        "password" -> jsStr(r.password),
        "enabled" -> jsBool(r.enabled),
        "admin" -> jsBool(r.admin),
        "fullName" -> jsTriStr(r.fullName),
        "expirePassword" -> jsBool(r.expirePassword)
      )

  given RootJsonFormat[ProfileModificationRequest] with
    def read(json: JsValue): ProfileModificationRequest =
      val o = json.asJsObject.fields
      if o.contains("readerApiPassword") then
        throw DeserializationException(
          "readerApiPassword is no longer supported; use generateReaderApiPassword"
        )
      ProfileModificationRequest(
        currentPassword = requiredStringField(o, "currentPassword"),
        newPassword = optStrField(o, "newPassword"),
        email = nullableClearableStrField(o, "email"),
        newApiKey = optBoolField(o, "newApiKey"),
        generateReaderApiPassword = optBoolField(o, "generateReaderApiPassword"),
        clearReaderApiPassword = optBoolField(o, "clearReaderApiPassword")
      )

    def write(p: ProfileModificationRequest): JsValue =
      JsObject(
        "currentPassword" -> JsString(p.currentPassword),
        "newPassword" -> jsStr(p.newPassword),
        "email" -> jsStr(p.email),
        "newApiKey" -> jsBool(p.newApiKey),
        "generateReaderApiPassword" -> jsBool(p.generateReaderApiPassword),
        "clearReaderApiPassword" -> jsBool(p.clearReaderApiPassword)
      )

  given RootJsonFormat[ProfileSaveResponse] with
    def read(json: JsValue): ProfileSaveResponse =
      val o = json.asJsObject.fields
      ProfileSaveResponse(readerApiPassword = optStrField(o, "readerApiPassword"))

    def write(r: ProfileSaveResponse): JsValue =
      JsObject("readerApiPassword" -> jsStr(r.readerApiPassword))

  given RootJsonFormat[ServerInfo] with
    def read(json: JsValue): ServerInfo =
      throw UnsupportedOperationException("ServerInfo is response-only")

    def write(s: ServerInfo): JsValue =
      JsObject(
        "announcement" -> jsStr(s.announcement),
        "version" -> JsString(s.version),
        "gitCommit" -> jsStr(s.gitCommit),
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

  given RootJsonFormat[Subscription] with
    def read(json: JsValue): Subscription =
      val o = json.asJsObject.fields
      Subscription(
        id = optStrField(o, "id"),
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

    def write(s: Subscription): JsValue =
      JsObject(
        "id" -> jsStr(s.id),
        "name" -> jsStr(s.name),
        "feedUrl" -> jsStr(s.feedUrl),
        "message" -> jsStr(s.message),
        "errorCount" -> jsInt(s.errorCount),
        "lastRefresh" -> jsStr(s.lastRefresh),
        "lastForceRefresh" -> jsStr(s.lastForceRefresh),
        "unread" -> jsInt(s.unread),
        "categoryId" -> jsStr(s.categoryId),
        "position" -> jsInt(s.position),
        "filter" -> jsStr(s.filter)
      )

  given RootJsonFormat[Category] with
    private val subFmt = summon[RootJsonFormat[Subscription]]

    def read(json: JsValue): Category =
      val o = json.asJsObject.fields
      val children = o.get("children") match
        case Some(JsArray(elems)) => elems.toList.map(read)
        case _ => Nil
      val feeds = o.get("feeds") match
        case Some(JsArray(elems)) => elems.toList.map(subFmt.read)
        case _ => Nil
      Category(
        id = requiredStringField(o, "id", Some("category id required")),
        name = strFieldOr(o, "name", ""),
        expanded = boolFieldOr(o, "expanded", true),
        position = optIntField(o, "position"),
        parentId = optStrField(o, "parentId"),
        parentName = optStrField(o, "parentName"),
        children = children,
        feeds = feeds
      )

    def write(c: Category): JsValue =
      JsObject(
        "id" -> JsString(c.id),
        "name" -> JsString(c.name),
        "expanded" -> JsBoolean(c.expanded),
        "position" -> jsInt(c.position),
        "parentId" -> jsStr(c.parentId),
        "parentName" -> jsStr(c.parentName),
        "children" -> JsArray(c.children.map(write).toVector),
        "feeds" -> JsArray(c.feeds.map(subFmt.write).toVector)
      )

  given RootJsonFormat[UnreadCount] with
    def read(json: JsValue): UnreadCount =
      val o = json.asJsObject.fields
      UnreadCount(
        id = requiredStringField(o, "id"),
        unreadCount = requiredIntField(o, "unreadCount")
      )

    def write(u: UnreadCount): JsValue =
      JsObject(
        "id" -> JsString(u.id),
        "unreadCount" -> JsNumber(u.unreadCount)
      )

  given RootJsonFormat[Entry] with
    def read(json: JsValue): Entry =
      val o = json.asJsObject.fields
      val tags = o.get("tags") match
        case Some(JsArray(elems)) => elems.toList.collect { case JsString(s) => s }
        case _ => Nil
      Entry(
        id = requiredStringField(o, "id", Some("entry id required")),
        guid = optStrField(o, "guid"),
        title = optStrField(o, "title"),
        url = optStrField(o, "url"),
        read = boolFieldOr(o, "read", false),
        starred = boolFieldOr(o, "starred", false),
        published = optLongField(o, "published"),
        updated = optLongField(o, "updated"),
        tags = tags,
        content = optStrField(o, "content"),
        author = optStrField(o, "author"),
        feedName = optStrField(o, "feedName"),
        feedUrl = optStrField(o, "feedUrl"),
        feedId = optStrField(o, "feedId"),
        iconUrl = optStrField(o, "iconUrl")
      )

    def write(e: Entry): JsValue =
      JsObject(
        "id" -> JsString(e.id),
        "guid" -> jsStr(e.guid),
        "title" -> jsStr(e.title),
        "url" -> jsStr(e.url),
        "read" -> JsBoolean(e.read),
        "starred" -> JsBoolean(e.starred),
        "published" -> jsLong(e.published),
        "updated" -> jsLong(e.updated),
        "tags" -> JsArray(e.tags.map(JsString(_)).toVector),
        "content" -> jsStr(e.content),
        "author" -> jsStr(e.author),
        "feedName" -> jsStr(e.feedName),
        "feedUrl" -> jsStr(e.feedUrl),
        "feedId" -> jsStr(e.feedId),
        "iconUrl" -> jsStr(e.iconUrl)
      )

  given RootJsonFormat[Entries] with
    private val entFmt = summon[RootJsonFormat[Entry]]

    def read(json: JsValue): Entries =
      val o = json.asJsObject.fields
      val ent = o.get("entries") match
        case Some(JsArray(elems)) => elems.toList.map(entFmt.read)
        case _ => Nil
      Entries(
        name = optStrField(o, "name"),
        feedLink = optStrField(o, "feedLink"),
        message = optStrField(o, "message"),
        errorCount = optIntField(o, "errorCount"),
        offset = intFieldOr(o, "offset", 0),
        limit = intFieldOr(o, "limit", 0),
        hasMore = boolFieldOr(o, "hasMore", false),
        timestamp = longFieldOr(o, "timestamp", 0L),
        ignoredReadStatus = boolFieldOr(o, "ignoredReadStatus", false),
        entries = ent
      )

    def write(e: Entries): JsValue =
      JsObject(
        "name" -> jsStr(e.name),
        "feedLink" -> jsStr(e.feedLink),
        "message" -> jsStr(e.message),
        "errorCount" -> jsInt(e.errorCount),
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
        "parentId" -> jsStr(r.parentId)
      )

  given RootJsonFormat[CategoryModificationRequest] with
    def read(json: JsValue): CategoryModificationRequest =
      val o = json.asJsObject.fields
      CategoryModificationRequest(
        id = requiredStringField(o, "id"),
        name = optStrField(o, "name"),
        parentId = optStrField(o, "parentId"),
        position = optIntField(o, "position")
      )

    def write(r: CategoryModificationRequest): JsValue =
      JsObject(
        "id" -> JsString(r.id),
        "name" -> jsStr(r.name),
        "parentId" -> jsStr(r.parentId),
        "position" -> jsInt(r.position)
      )

  given RootJsonFormat[CollapseRequest] with
    def read(json: JsValue): CollapseRequest =
      val o = json.asJsObject.fields
      CollapseRequest(
        id = requiredStringField(o, "id"),
        collapse = requiredBooleanField(o, "collapse")
      )

    def write(r: CollapseRequest): JsValue =
      JsObject(
        "id" -> JsString(r.id),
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
    private val itemFormat = summon[RootJsonFormat[EntryMarkItem]]

    def read(json: JsValue): MultipleMarkRequest =
      val o = json.asJsObject.fields
      val requests =
        o.get("requests") match
          case Some(JsArray(elems)) => elems.toList.map(itemFormat.read)
          case _ => throw DeserializationException("requests required")
      MultipleMarkRequest(requests)

    def write(r: MultipleMarkRequest): JsValue =
      JsObject(
        "requests" -> JsArray(r.requests.map(itemFormat.write).toVector)
      )

  given RootJsonFormat[StarRequest] with
    def read(json: JsValue): StarRequest =
      val o = json.asJsObject.fields
      StarRequest(
        id = requiredStringField(o, "id"),
        feedId = requiredStringField(o, "feedId"),
        starred = requiredBooleanField(o, "starred")
      )

    def write(r: StarRequest): JsValue =
      JsObject(
        "id" -> JsString(r.id),
        "feedId" -> JsString(r.feedId),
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
      val excl = o.get("excludedSubscriptions") match
        case Some(JsArray(elems)) =>
          Some(
            elems.toList.map:
              case JsString(s) => s
              case _ => throw DeserializationException("excludedSubscriptions must contain only strings")
          )
        case _ => None
      MarkRequest(
        id = requiredStringField(o, "id"),
        read = optBoolField(o, "read"),
        olderThan = optLongField(o, "olderThan"),
        insertedBefore = optLongField(o, "insertedBefore"),
        keywords = optStrField(o, "keywords"),
        excludedSubscriptions = excl
      )

    def write(m: MarkRequest): JsValue =
      JsObject(
        "id" -> JsString(m.id),
        "read" -> jsBool(m.read),
        "olderThan" -> jsLong(m.olderThan),
        "insertedBefore" -> jsLong(m.insertedBefore),
        "keywords" -> jsStr(m.keywords),
        "excludedSubscriptions" -> m.excludedSubscriptions
          .map(xs => JsArray(xs.map(JsString(_)).toVector))
          .getOrElse(JsNull)
      )

  given RootJsonFormat[IdRequest] with
    def read(json: JsValue): IdRequest =
      val o = json.asJsObject.fields
      IdRequest(requiredStringField(o, "id"))

    def write(r: IdRequest): JsValue =
      JsObject("id" -> JsString(r.id))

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
        "title" -> jsStr(r.title)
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
        "categoryId" -> jsStr(r.categoryId)
      )

  given RootJsonFormat[FeedModificationRequest] with
    def read(json: JsValue): FeedModificationRequest =
      val o = json.asJsObject.fields
      FeedModificationRequest(
        id = requiredStringField(o, "id"),
        name = optStrField(o, "name"),
        categoryId = optStrField(o, "categoryId"),
        position = optIntField(o, "position"),
        filter = triStateStrField(o, "filter", Some("filter must be string or null")),
        pushNotificationsEnabled = optBoolField(o, "pushNotificationsEnabled"),
        autoMarkAsReadAfterDays = optIntField(o, "autoMarkAsReadAfterDays"),
        url = optStrField(o, "url")
      )

    def write(m: FeedModificationRequest): JsValue =
      JsObject(
        "id" -> JsString(m.id),
        "name" -> jsStr(m.name),
        "categoryId" -> jsStr(m.categoryId),
        "position" -> jsInt(m.position),
        "filter" -> jsTriStr(m.filter),
        "pushNotificationsEnabled" -> jsBool(m.pushNotificationsEnabled),
        "autoMarkAsReadAfterDays" -> jsInt(m.autoMarkAsReadAfterDays),
        "url" -> jsStr(m.url)
      )

  given unreadCountsListJsonFormat: RootJsonFormat[List[UnreadCount]] =
    listFormat[UnreadCount]("array of UnreadCount expected")

  given RootJsonFormat[UUID] with
    def write(id: UUID): JsValue = JsString(id.toString)

    def read(json: JsValue): UUID =
      json match
        case JsString(s) =>
          ResourceId.parse(s).getOrElse(throw DeserializationException("UUID expected"))
        case _ => throw DeserializationException("UUID expected")

  given RootJsonFormat[Long] with
    def write(n: Long): JsValue = JsNumber(n)

    def read(json: JsValue): Long =
      json match
        case JsNumber(n) if n.isValidLong => n.longValue
        case _ => throw DeserializationException("Long expected")

package press.backend.api

import org.apache.pekko.http.scaladsl.marshallers.sprayjson.SprayJsonSupport
import press.backend.api.dto.*
import spray.json.DefaultJsonProtocol
import spray.json.DeserializationException
import spray.json.JsBoolean
import spray.json.JsNull
import spray.json.JsNumber
import spray.json.JsObject
import spray.json.JsString
import spray.json.JsValue
import spray.json.RootJsonFormat

object JsonFormats extends SprayJsonSupport, DefaultJsonProtocol:
  given RootJsonFormat[ApiError] = jsonFormat2(ApiError.apply)
  given RootJsonFormat[InitialSetupRequest] = jsonFormat3(InitialSetupRequest.apply)
  given RootJsonFormat[RegistrationRequest] = jsonFormat3(RegistrationRequest.apply)

  given RootJsonFormat[SharingSettings] = jsonFormat8(SharingSettings.apply)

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
      val sharing = o.get("sharingSettings") match
        case Some(js) => js.convertTo[SharingSettings]
        case None => d.sharingSettings
      d.copy(
        readingMode = str("readingMode", d.readingMode),
        readingOrder = str("readingOrder", d.readingOrder),
        showRead = bool("showRead", d.showRead),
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
        primaryColor = strOpt("primaryColor", d.primaryColor)
      )

    def write(s: Settings): JsValue =
      val sh = summon[RootJsonFormat[SharingSettings]]
      JsObject(
        "readingMode" -> JsString(s.readingMode),
        "readingOrder" -> JsString(s.readingOrder),
        "showRead" -> JsBoolean(s.showRead),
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
        "primaryColor" -> s.primaryColor.map(JsString(_)).getOrElse(JsNull)
      )

  given RootJsonFormat[UserModel] = jsonFormat9(UserModel.apply)

  given RootJsonFormat[ProfileModificationRequest] with
    def read(json: JsValue): ProfileModificationRequest =
      val o = json.asJsObject.fields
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
      ProfileModificationRequest(cp, np, em, nak)

    def write(p: ProfileModificationRequest): JsValue =
      JsObject(
        "currentPassword" -> JsString(p.currentPassword),
        "newPassword" -> p.newPassword.map(JsString(_)).getOrElse(JsNull),
        "email" -> p.email.map(JsString(_)).getOrElse(JsNull),
        "newApiKey" -> p.newApiKey.map(JsBoolean(_)).getOrElse(JsNull)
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

package press.backend.api

import org.apache.pekko.http.scaladsl.model.ContentTypes
import org.apache.pekko.http.scaladsl.model.HttpCharsets
import org.apache.pekko.http.scaladsl.model.HttpEntity
import org.apache.pekko.http.scaladsl.model.MediaTypes
import org.apache.pekko.http.scaladsl.model.StatusCodes
import org.apache.pekko.http.scaladsl.model.ContentType
import org.apache.pekko.http.scaladsl.server.AuthenticationFailedRejection
import org.apache.pekko.http.scaladsl.server.Directives.*
import org.apache.pekko.http.scaladsl.server.RejectionHandler
import org.apache.pekko.http.scaladsl.server.Directive
import org.apache.pekko.http.scaladsl.server.Directive0
import org.apache.pekko.http.scaladsl.server.Route
import org.apache.pekko.http.scaladsl.server.directives.SecurityDirectives.authorize
import org.apache.pekko.stream.Materializer
import org.apache.pekko.util.ByteString
import press.backend.api.dto.AdminSaveUserRequest
import press.backend.api.dto.AddCategoryRequest
import press.backend.api.dto.ApiError
import press.backend.api.dto.CategoryModificationRequest
import press.backend.api.dto.CollapseRequest
import press.backend.api.dto.IdRequest
import press.backend.api.dto.InitialSetupRequest
import press.backend.api.dto.MarkRequest
import press.backend.api.dto.MultipleMarkRequest
import press.backend.api.dto.FeedInfoRequest
import press.backend.api.dto.FeedModificationRequest
import press.backend.api.dto.ProfileModificationRequest
import press.backend.api.dto.ProfileSaveResponse
import press.backend.api.dto.RegistrationRequest
import press.backend.api.dto.ServerInfo
import press.backend.api.dto.Settings
import press.backend.api.dto.StarRequest
import press.backend.api.dto.SubscribeRequest
import press.backend.api.dto.TagRequest
import press.backend.api.dto.UiEventsTokenResponse
import press.backend.config.AppConfig
import press.backend.repository.jdbc.JdbcUserRepository
import press.backend.service.AdminUserService
import press.backend.service.CategoryService
import press.backend.service.EntryService
import press.backend.service.FeedService
import press.backend.service.OpmlService
import press.backend.service.InitialSetupService
import press.backend.service.RegistrationService
import press.backend.service.UserProfileService
import press.backend.service.ImageProxyService
import press.backend.service.UserSettingsService
import press.backend.greader.GReaderSessionStore
import press.backend.realtime.UiUpdateNotifier
import javax.sql.DataSource
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.blocking
import scala.util.Using
import org.slf4j.LoggerFactory
import spray.json.JsArray
import spray.json.JsString

object PressRoutes:
  private val log = LoggerFactory.getLogger(getClass.getName.stripSuffix("$"))

  def build(ds: DataSource, cfg: AppConfig)(using ExecutionContext, Materializer): Route =
    import JsonFormats.given
    val greaderSessions = GReaderSessionStore.create(ds)
    val authRejectionHandler =
      RejectionHandler
        .newBuilder()
        .handle:
          case _: AuthenticationFailedRejection =>
            complete(
              (StatusCodes.Unauthorized, ApiError("Authentication failed", Some("UNAUTHORIZED")))
            )
        .result()
        .withFallback(RejectionHandler.default)
    RequestLoggingDirectives.withRequestMdcAndAccessLog(cfg):
      handleRejections(authRejectionHandler):
        concat(
      pathPrefix("assets"):
        get:
          getFromResourceDirectory("public/assets"),
      get:
        path("favicon.ico"):
          getFromResource("public/favicon.ico"),
      get:
        pathEndOrSingleSlash:
          getFromResource("public/index.html"),
      pathPrefix("rest"):
        concat(
        get:
          path("ui" / "events"):
            parameter("token".?): tokenOpt =>
              tokenOpt.flatMap(t => UiUpdateNotifier.validateToken(t.trim)) match
                case None =>
                  complete((StatusCodes.Unauthorized, ApiError("Authentication failed", Some("UNAUTHORIZED"))))
                case Some(userId) =>
                  val sseContentType =
                    ContentType.parse("text/event-stream") match
                      case Right(ct) => ct
                      case Left(_) => ContentTypes.`text/plain(UTF-8)`
                  val stream =
                    UiUpdateNotifier
                      .subscribe(userId)
                      .map(ev => ByteString(UiUpdateNotifier.toSseData(ev)))
                  complete(HttpEntity.Chunked.fromData(sseContentType, stream)),
        get:
          path("server" / "get"):
            val info = blocking:
              Using.resource(ds.getConnection): c =>
                serverInfo(cfg, JdbcUserRepository.countUsers(c) == 0)
            complete(info),
        post:
          path("user" / "initialSetup"):
            entity(as[InitialSetupRequest]): req =>
              onSuccess(Future(blocking(InitialSetupService.run(ds, cfg, req)))):
                case Right(_) => complete(StatusCodes.OK)
                case Left(err) =>
                  log.warn("initialSetupFailure code={}", err.code.getOrElse("unknown"))
                  complete((StatusCodes.BadRequest, err)),
        post:
          path("user" / "register"):
            entity(as[RegistrationRequest]): req =>
              onSuccess(Future(blocking(RegistrationService.run(ds, cfg, req)))):
                case Right(_) => complete(StatusCodes.OK)
                case Left(err) => complete((StatusCodes.BadRequest, err)),
        AuthDirectives.authenticatePress(ds): (auth: AuthUser) =>
          def requirePasswordCurrent(a: AuthUser): Directive0 =
            Directive { inner => ctx =>
              if !a.passwordChangeRequired then inner(())(ctx)
              else
                ctx.complete(
                  (
                    StatusCodes.Forbidden,
                    ApiError("Change your password to continue.", Some("PASSWORD_MUST_CHANGE"))
                  )
                )
            }
          concat(
            get:
              path("server" / "proxy"):
                parameters("u"): u =>
                  ImageProxyService.proxy(cfg, u) match
                    case Left((code, err)) => complete((code, err))
                    case Right((bytes, ct)) => complete(HttpEntity(ct, bytes)),
            pathPrefix("user"):
              concat(
                path("events" / "token"):
                  post:
                    val (token, expiresInSeconds) = UiUpdateNotifier.issueToken(auth.userId)
                    complete(UiEventsTokenResponse(token = token, expiresInSeconds = expiresInSeconds)),
                path("profile" / "deleteAccount"):
                  post:
                    onSuccess(Future(blocking(UserProfileService.deleteOwnAccount(ds, cfg, auth)))):
                      case Right(_) => complete(StatusCodes.OK)
                      case Left(err) =>
                        val sc = err.code match
                          case Some("FORBIDDEN") => StatusCodes.Forbidden
                          case Some("NOT_FOUND") => StatusCodes.NotFound
                          case _ => StatusCodes.BadRequest
                        complete((sc, err)),
                path("profile"):
                  (get:
                    onSuccess(Future(blocking(UserProfileService.get(ds, auth)))):
                      case Some(m) => complete(m)
                      case None => complete(StatusCodes.NotFound)
                  ~ post:
                    entity(as[ProfileModificationRequest]): req =>
                      onSuccess(Future(blocking(UserProfileService.save(ds, cfg, auth, req)))):
                        case Right(r: ProfileSaveResponse) => complete(r)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err))),
                requirePasswordCurrent(auth):
                  path("settings"):
                    (get:
                      onSuccess(Future(blocking(UserSettingsService.get(ds, auth))))(complete(_))
                    ~ post:
                      entity(as[Settings]): body =>
                        onSuccess(Future(blocking(UserSettingsService.save(ds, auth, body)))):
                          case Right(_) => complete(StatusCodes.OK)
                          case Left(err) => complete((StatusCodes.BadRequest, err)))
              ),
            requirePasswordCurrent(auth):
              concat(
            pathPrefix("category"):
              concat(
                get:
                  path("get"):
                    onSuccess(Future(blocking(CategoryService.getTree(ds, auth))))(complete(_)),
                get:
                  path("entries"):
                    parameters(
                      "id".?,
                      "readType".?,
                      "newerThan".as[Long].?,
                      "offset".as[Int].?(0),
                      "limit".as[Int].?(20),
                      "order".?,
                      "keywords".?,
                      "excludedSubscriptionIds".?,
                      "tag".?,
                      "includeContent".as[Boolean].?(false)
                    ): (id, readType, newerThan, offset, limit, order, keywords, excl, tag, includeContent) =>
                      onSuccess(
                        Future(
                          blocking(
                            CategoryService.entries(
                              ds,
                              auth,
                              id,
                              readType,
                              newerThan,
                              offset,
                              limit,
                              order,
                              keywords,
                              excl,
                              tag,
                              includeContent
                            )
                          )
                        )
                      ):
                        case Right(e) => complete(e)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err)),
                get:
                  path("entriesAsFeed"):
                    parameters(
                      "id",
                      "readType".?,
                      "newerThan".as[Long].?,
                      "offset".as[Int].?(0),
                      "limit".as[Int].?(20),
                      "order".?,
                      "keywords".?,
                      "excludedSubscriptionIds".?,
                      "tag".?
                    ): (id, readType, newerThan, offset, limit, order, keywords, excl, tag) =>
                      onSuccess(
                        Future(
                          blocking(
                            CategoryService.entriesAsRssXml(
                              ds,
                              auth,
                              Some(id),
                              readType,
                              newerThan,
                              offset,
                              limit,
                              order,
                              keywords,
                              excl,
                              tag
                            )
                          )
                        )
                      ):
                        case Right(xml) =>
                          complete(
                            HttpEntity(
                              MediaTypes.`application/xml`.toContentType(HttpCharsets.`UTF-8`),
                              xml
                            )
                          )
                        case Left(err) =>
                          val sc = err.code match
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err)),
                get:
                  path("unreadCount"):
                    onSuccess(Future(blocking(CategoryService.unreadCounts(ds, auth))))(complete(_)),
                post:
                  path("mark"):
                    entity(as[MarkRequest]): req =>
                      onSuccess(Future(blocking(CategoryService.mark(ds, auth, req)))):
                        case Right(_) => complete(StatusCodes.OK)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err)),
                post:
                  path("add"):
                    entity(as[AddCategoryRequest]): req =>
                      onSuccess(Future(blocking(CategoryService.addCategory(ds, auth, req)))):
                        case Right(newId) => complete(newId)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err)),
                post:
                  path("delete"):
                    entity(as[IdRequest]): req =>
                      onSuccess(Future(blocking(CategoryService.deleteCategory(ds, auth, req.id)))):
                        case Right(_) => complete(StatusCodes.OK)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err)),
                post:
                  path("modify"):
                    entity(as[CategoryModificationRequest]): req =>
                      onSuccess(Future(blocking(CategoryService.modifyCategory(ds, auth, req)))):
                        case Right(_) => complete(StatusCodes.OK)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err)),
                post:
                  path("collapse"):
                    entity(as[CollapseRequest]): req =>
                      onSuccess(Future(blocking(CategoryService.collapseCategory(ds, auth, req)))):
                        case Right(_) => complete(StatusCodes.OK)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err))
              ),
            pathPrefix("feed"):
              concat(
                post:
                  path("fetch"):
                    entity(as[FeedInfoRequest]): req =>
                      onSuccess(Future(blocking(FeedService.fetchInfo(req)))):
                        case Right(info) => complete(info)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("FETCH_FAILED") | Some("PARSE_FAILED") => StatusCodes.InternalServerError
                            case _ => StatusCodes.BadRequest
                          complete((sc, err)),
                post:
                  path("subscribe"):
                    entity(as[SubscribeRequest]): req =>
                      onSuccess(Future(blocking(FeedService.subscribe(ds, auth, req)))):
                        case Right(subId) => complete(subId)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("FETCH_FAILED") | Some("PARSE_FAILED") =>
                              StatusCodes.ServiceUnavailable
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err)),
                post:
                  path("unsubscribe"):
                    entity(as[IdRequest]): req =>
                      onSuccess(Future(blocking(FeedService.unsubscribe(ds, auth, req.id)))):
                        case Right(_) => complete(StatusCodes.OK)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err)),
                get:
                  path("entries"):
                    parameters(
                      "id",
                      "readType".?,
                      "newerThan".as[Long].?,
                      "offset".as[Int].?(0),
                      "limit".as[Int].?(20),
                      "order".?,
                      "keywords".?,
                      "includeContent".as[Boolean].?(false)
                    ): (id, readType, newerThan, offset, limit, order, keywords, includeContent) =>
                      id.toLongOption match
                        case None =>
                          complete((StatusCodes.BadRequest, ApiError("invalid id", Some("BAD_REQUEST"))))
                        case Some(subId) =>
                          onSuccess(
                            Future(
                              blocking(
                                FeedService.entries(
                                  ds,
                                  auth,
                                  subId,
                                  readType,
                                  newerThan,
                                  offset,
                                  limit,
                                  order,
                                  keywords,
                                  includeContent
                                )
                              )
                            )
                          ):
                            case Right(e) => complete(e)
                            case Left(err) =>
                              val sc = err.code match
                                case Some("NOT_FOUND") => StatusCodes.NotFound
                                case _ => StatusCodes.BadRequest
                              complete((sc, err)),
                get:
                  path("entriesAsFeed"):
                    parameters(
                      "id",
                      "readType".?,
                      "newerThan".as[Long].?,
                      "offset".as[Int].?(0),
                      "limit".as[Int].?(20),
                      "order".?,
                      "keywords".?
                    ): (id, readType, newerThan, offset, limit, order, keywords) =>
                      id.toLongOption match
                        case None =>
                          complete((StatusCodes.BadRequest, ApiError("invalid id", Some("BAD_REQUEST"))))
                        case Some(subId) =>
                          onSuccess(
                            Future(
                              blocking(
                                FeedService.entriesAsRssXml(
                                  ds,
                                  auth,
                                  subId,
                                  readType,
                                  newerThan,
                                  offset,
                                  limit,
                                  order,
                                  keywords,
                                  includeContent = true
                                )
                              )
                            )
                          ):
                            case Right(xml) =>
                              complete(
                                HttpEntity(
                                  MediaTypes.`application/xml`.toContentType(HttpCharsets.`UTF-8`),
                                  xml
                                )
                              )
                            case Left(err) =>
                              val sc = err.code match
                                case Some("NOT_FOUND") => StatusCodes.NotFound
                                case _ => StatusCodes.BadRequest
                              complete((sc, err)),
                get:
                  path("refreshAll"):
                    onSuccess(Future(blocking(FeedService.refreshAll(ds, auth)))):
                      case Right(_) => complete(StatusCodes.OK)
                      case Left(err) => complete((StatusCodes.BadRequest, err)),
                get:
                  path("refresh"):
                    parameters("id"): id =>
                      id.toLongOption match
                        case None =>
                          complete((StatusCodes.BadRequest, ApiError("invalid id", Some("BAD_REQUEST"))))
                        case Some(subId) =>
                          onSuccess(Future(blocking(FeedService.refreshOne(ds, auth, subId)))):
                            case Right(_) => complete(StatusCodes.OK)
                            case Left(err) =>
                              val sc = err.code match
                                case Some("NOT_FOUND") => StatusCodes.NotFound
                                case _ => StatusCodes.BadRequest
                              complete((sc, err)),
                get:
                  path("favicon" / Segment): raw =>
                    raw.toLongOption match
                      case None =>
                        complete((StatusCodes.BadRequest, ApiError("invalid id", Some("BAD_REQUEST"))))
                      case Some(sid) =>
                        onSuccess(Future(blocking(FeedService.faviconPng(ds, auth, sid)))):
                          case Right(bytes) =>
                            complete(HttpEntity(MediaTypes.`image/png`, bytes))
                          case Left(err) =>
                            val sc = err.code match
                              case Some("NOT_FOUND") => StatusCodes.NotFound
                              case _ => StatusCodes.BadRequest
                            complete((sc, err)),
                get:
                  path("export"):
                    val xml = blocking(OpmlService.exportOpml(ds, auth))
                    complete(
                      HttpEntity(
                        MediaTypes.`application/xml`.toContentType(HttpCharsets.`UTF-8`),
                        xml
                      )
                    ),
                post:
                  path("import"):
                    fileUpload("file"): (_, src) =>
                      onSuccess(src.runFold(ByteString.empty)(_ ++ _)): bs =>
                        onSuccess(Future(blocking(OpmlService.importOpml(ds, auth, bs.toArray)))):
                          case Right(_) => complete(StatusCodes.OK)
                          case Left(err) => complete((StatusCodes.BadRequest, err)),
                get:
                  path("get" / Segment): raw =>
                    raw.toLongOption match
                      case None =>
                        complete((StatusCodes.BadRequest, ApiError("invalid id", Some("BAD_REQUEST"))))
                      case Some(subId) =>
                        onSuccess(Future(blocking(FeedService.getSubscription(ds, auth, subId)))):
                          case Right(sub) => complete(sub)
                          case Left(err) =>
                            val sc = err.code match
                              case Some("NOT_FOUND") => StatusCodes.NotFound
                              case _ => StatusCodes.BadRequest
                            complete((sc, err)),
                post:
                  path("modify"):
                    entity(as[FeedModificationRequest]): req =>
                      onSuccess(Future(blocking(FeedService.modify(ds, auth, req)))):
                        case Right(_) => complete(StatusCodes.OK)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err)),
                post:
                  path("mark"):
                    entity(as[MarkRequest]): req =>
                      onSuccess(Future(blocking(FeedService.markFeed(ds, auth, req)))):
                        case Right(_) => complete(StatusCodes.OK)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err))
              ),
            pathPrefix("entry"):
              concat(
                get:
                  path("get"):
                    parameters("id")((id: String) =>
                      onSuccess(Future(blocking(EntryService.getEntry(ds, auth, id)))):
                        case Right(e) => complete(e)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err))
                    ),
                post:
                  path("mark"):
                    entity(as[MarkRequest]): req =>
                      onSuccess(Future(blocking(EntryService.mark(ds, auth, req)))):
                        case Right(_) => complete(StatusCodes.OK)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err)),
                post:
                  path("markMultiple"):
                    entity(as[MultipleMarkRequest]): req =>
                      onSuccess(Future(blocking(EntryService.markMultiple(ds, auth, req)))):
                        case Right(_) => complete(StatusCodes.OK)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err)),
                post:
                  path("star"):
                    entity(as[StarRequest]): req =>
                      onSuccess(Future(blocking(EntryService.star(ds, auth, req)))):
                        case Right(_) => complete(StatusCodes.OK)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err)),
                get:
                  path("tags"):
                    onSuccess(Future(blocking(EntryService.listTags(ds, auth)))): tags =>
                      val body = JsArray(tags.map(JsString(_)).toVector).compactPrint
                      complete(HttpEntity(ContentTypes.`application/json`, body)),
                post:
                  path("tag"):
                    entity(as[TagRequest]): req =>
                      onSuccess(Future(blocking(EntryService.tag(ds, auth, req)))):
                        case Right(_) => complete(StatusCodes.OK)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err))
              ),
            pathPrefix("admin"):
              authorize(auth.isAdmin):
                concat(
                  pathPrefix("user"):
                    concat(
                      post:
                        path("save"):
                          entity(as[AdminSaveUserRequest]): req =>
                            onSuccess(Future(blocking(AdminUserService.save(ds, cfg, auth, req)))):
                              case Right(id) => complete(id)
                              case Left(err) =>
                                val sc = err.code match
                                  case Some("FORBIDDEN_ROLE") => StatusCodes.Forbidden
                                  case Some("CONFLICT") => StatusCodes.Conflict
                                  case Some("NOT_FOUND") => StatusCodes.NotFound
                                  case _ => StatusCodes.BadRequest
                                complete((sc, err)),
                      get:
                        path("get" / LongNumber): uid =>
                          onSuccess(Future(blocking(AdminUserService.getUser(ds, uid)))):
                            case Right(m) => complete(m)
                            case Left(err) =>
                              val sc = err.code match
                                case Some("NOT_FOUND") => StatusCodes.NotFound
                                case _ => StatusCodes.BadRequest
                              complete((sc, err)),
                      get:
                        path("getAll"):
                          import JsonFormats.given
                          complete(blocking(AdminUserService.listUsers(ds))),
                      post:
                        path("delete"):
                          entity(as[IdRequest]): req =>
                            onSuccess(Future(blocking(AdminUserService.deleteUser(ds, auth, req.id)))):
                              case Right(_) => complete(StatusCodes.OK)
                              case Left(err) =>
                                val sc = err.code match
                                  case Some("FORBIDDEN_ROLE") => StatusCodes.Forbidden
                                  case Some("NOT_FOUND") => StatusCodes.NotFound
                                  case _ => StatusCodes.BadRequest
                                complete((sc, err))
                    ),
                  get:
                    path("metrics"):
                      complete(blocking(AdminUserService.metrics(ds)))
                )
              )
          )
        )
      ,
      GReaderRoutes.build(ds, greaderSessions)
      )

  private def serverInfo(cfg: AppConfig, initialSetupRequired: Boolean) =
    ServerInfo(
      announcement = None,
      version = cfg.appVersion,
      gitCommit = None,
      allowRegistrations = cfg.allowRegistrations,
      emailAddressRequired = cfg.emailAddressRequired,
      smtpEnabled = false,
      demoAccountEnabled = cfg.demoAccountEnabled,
      websocketEnabled = false,
      websocketPingInterval = 0L,
      treeReloadInterval = cfg.treeReloadIntervalMs,
      forceRefreshCooldownDuration = 0L,
      initialSetupRequired = initialSetupRequired,
      minimumPasswordLength = cfg.minimumPasswordLength,
      pushNotificationsEnabled = false
    )

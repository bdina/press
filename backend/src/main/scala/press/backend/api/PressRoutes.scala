package press.backend.api

import org.apache.pekko.http.scaladsl.model.ContentTypes
import org.apache.pekko.http.scaladsl.model.HttpCharsets
import org.apache.pekko.http.scaladsl.model.HttpEntity
import org.apache.pekko.http.scaladsl.model.MediaTypes
import org.apache.pekko.http.scaladsl.model.StatusCodes
import org.apache.pekko.http.scaladsl.model.ContentType
import org.apache.pekko.http.scaladsl.model.headers.`Cache-Control`
import org.apache.pekko.http.scaladsl.model.headers.CacheDirectives
import org.apache.pekko.http.scaladsl.model.headers.RawHeader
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
import press.backend.metrics.PressMetrics
import press.backend.realtime.UiUpdateNotifier
import javax.sql.DataSource
import scala.concurrent.ExecutionContext
import scala.util.Using
import org.slf4j.LoggerFactory
import spray.json.JsArray
import spray.json.JsString

object PressRoutes:
  private val log = LoggerFactory.getLogger(getClass.getName.stripSuffix("$"))

  def build(ds: DataSource, cfg: AppConfig, blockingEc: ExecutionContext)(using
      ExecutionContext,
      Materializer
  ): Route =
    val metrics = PressMetrics.init(cfg.metrics)
    val _ = press.backend.cache.PressCache.init(cfg.cache, metrics)
    build(ds, cfg, blockingEc, metrics)

  def build(ds: DataSource, cfg: AppConfig, blockingEc: ExecutionContext, metrics: PressMetrics)(using
      ExecutionContext,
      Materializer
  ): Route =
    import JsonFormats.given
    if press.backend.cache.PressCache.current.metrics ne metrics then
      val _ = press.backend.cache.PressCache.init(cfg.cache, metrics)
    def rb[A](body: => A) = RouteBlocking.run(body)(using blockingEc)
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
    RequestLoggingDirectives.withRequestMdcAndAccessLog(cfg, metrics):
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
            onSuccess(
              rb:
                Using.resource(ds.getConnection): c =>
                  serverInfo(cfg, JdbcUserRepository.countUsers(c) == 0)
            )(complete(_)),
        post:
          path("user" / "initialSetup"):
            entity(as[InitialSetupRequest]): req =>
              onSuccess(rb(InitialSetupService.run(ds, cfg, req))):
                case Right(_) => complete(StatusCodes.OK)
                case Left(err) =>
                  log.warn("initialSetupFailure code={}", err.code.getOrElse("unknown"))
                  complete((StatusCodes.BadRequest, err)),
        post:
          path("user" / "register"):
            entity(as[RegistrationRequest]): req =>
              onSuccess(rb(RegistrationService.run(ds, cfg, req))):
                case Right(_) => complete(StatusCodes.OK)
                case Left(err) => complete((StatusCodes.BadRequest, err)),
        AuthDirectives.authenticatePress(ds, blockingEc): (auth: AuthUser) =>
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
                  onSuccess(rb(ImageProxyService.proxy(cfg, u))):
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
                    onSuccess(rb(UserProfileService.deleteOwnAccount(ds, cfg, auth))):
                      case Right(_) => complete(StatusCodes.OK)
                      case Left(err) =>
                        val sc = err.code match
                          case Some("FORBIDDEN") => StatusCodes.Forbidden
                          case Some("NOT_FOUND") => StatusCodes.NotFound
                          case _ => StatusCodes.BadRequest
                        complete((sc, err)),
                path("profile"):
                  (get:
                    onSuccess(rb(UserProfileService.get(ds, auth))):
                      case Some(m) => complete(m)
                      case None => complete(StatusCodes.NotFound)
                  ~ post:
                    entity(as[ProfileModificationRequest]): req =>
                      onSuccess(rb(UserProfileService.save(ds, cfg, auth, req))):
                        case Right(r: ProfileSaveResponse) => complete(r)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err))),
                requirePasswordCurrent(auth):
                  path("settings"):
                    (get:
                      onSuccess(rb(UserSettingsService.get(ds, auth)))(complete(_))
                    ~ post:
                      entity(as[Settings]): body =>
                        onSuccess(rb(UserSettingsService.save(ds, auth, body))):
                          case Right(_) => complete(StatusCodes.OK)
                          case Left(err) => complete((StatusCodes.BadRequest, err)))
              ),
            requirePasswordCurrent(auth):
              concat(
            pathPrefix("category"):
              concat(
                get:
                  path("get"):
                    onSuccess(rb(CategoryService.getTree(ds, auth)))(complete(_)),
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
                        rb(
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
                        rb(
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
                    onSuccess(rb(CategoryService.unreadCounts(ds, auth)))(complete(_)),
                post:
                  path("mark"):
                    entity(as[MarkRequest]): req =>
                      onSuccess(rb(CategoryService.mark(ds, auth, req))):
                        case Right(_) => complete(StatusCodes.OK)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err)),
                post:
                  path("add"):
                    entity(as[AddCategoryRequest]): req =>
                      onSuccess(rb(CategoryService.addCategory(ds, auth, req))):
                        case Right(newId) => complete(newId)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err)),
                post:
                  path("delete"):
                    entity(as[IdRequest]): req =>
                      onSuccess(rb(CategoryService.deleteCategory(ds, auth, req.id))):
                        case Right(_) => complete(StatusCodes.OK)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err)),
                post:
                  path("modify"):
                    entity(as[CategoryModificationRequest]): req =>
                      onSuccess(rb(CategoryService.modifyCategory(ds, auth, req))):
                        case Right(_) => complete(StatusCodes.OK)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err)),
                post:
                  path("collapse"):
                    entity(as[CollapseRequest]): req =>
                      onSuccess(rb(CategoryService.collapseCategory(ds, auth, req))):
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
                      onSuccess(rb(FeedService.fetchInfo(req, cfg.maxFeedFetchBytes))):
                        case Right(info) => complete(info)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("FETCH_FAILED") | Some("PARSE_FAILED") => StatusCodes.InternalServerError
                            case _ => StatusCodes.BadRequest
                          complete((sc, err)),
                post:
                  path("subscribe"):
                    entity(as[SubscribeRequest]): req =>
                      onSuccess(rb(FeedService.subscribe(ds, auth, req, cfg.maxFeedFetchBytes))):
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
                      onSuccess(rb(FeedService.unsubscribe(ds, auth, req.id))):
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
                            rb(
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
                            rb(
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
                    onSuccess(rb(FeedService.refreshAll(ds, auth, cfg.maxFeedFetchBytes))):
                      case Right(_) => complete(StatusCodes.OK)
                      case Left(err) => complete((StatusCodes.BadRequest, err)),
                get:
                  path("refresh"):
                    parameters("id"): id =>
                      id.toLongOption match
                        case None =>
                          complete((StatusCodes.BadRequest, ApiError("invalid id", Some("BAD_REQUEST"))))
                        case Some(subId) =>
                          onSuccess(rb(FeedService.refreshOne(ds, auth, subId, cfg.maxFeedFetchBytes))):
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
                        onSuccess(rb(FeedService.faviconPng(ds, auth, sid))):
                          case Right(bytes) =>
                            complete(HttpEntity(MediaTypes.`image/png`, bytes))
                          case Left(err) =>
                            val sc = err.code match
                              case Some("NOT_FOUND") => StatusCodes.NotFound
                              case _ => StatusCodes.BadRequest
                            complete((sc, err)),
                get:
                  path("export"):
                    onSuccess(rb(OpmlService.exportOpml(ds, auth))): xml =>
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
                        onSuccess(rb(OpmlService.importOpml(ds, auth, bs.toArray))):
                          case Right(_) => complete(StatusCodes.OK)
                          case Left(err) => complete((StatusCodes.BadRequest, err)),
                get:
                  path("get" / Segment): raw =>
                    raw.toLongOption match
                      case None =>
                        complete((StatusCodes.BadRequest, ApiError("invalid id", Some("BAD_REQUEST"))))
                      case Some(subId) =>
                        onSuccess(rb(FeedService.getSubscription(ds, auth, subId))):
                          case Right(sub) => complete(sub)
                          case Left(err) =>
                            val sc = err.code match
                              case Some("NOT_FOUND") => StatusCodes.NotFound
                              case _ => StatusCodes.BadRequest
                            complete((sc, err)),
                post:
                  path("modify"):
                    entity(as[FeedModificationRequest]): req =>
                      onSuccess(rb(FeedService.modify(ds, auth, req, cfg.maxFeedFetchBytes))):
                        case Right(_) => complete(StatusCodes.OK)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err)),
                post:
                  path("mark"):
                    entity(as[MarkRequest]): req =>
                      onSuccess(rb(FeedService.markFeed(ds, auth, req))):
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
                      onSuccess(rb(EntryService.getEntry(ds, auth, id))):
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
                      onSuccess(rb(EntryService.mark(ds, auth, req))):
                        case Right(_) => complete(StatusCodes.OK)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err)),
                post:
                  path("markMultiple"):
                    entity(as[MultipleMarkRequest]): req =>
                      onSuccess(rb(EntryService.markMultiple(ds, auth, req))):
                        case Right(_) => complete(StatusCodes.OK)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err)),
                post:
                  path("star"):
                    entity(as[StarRequest]): req =>
                      onSuccess(rb(EntryService.star(ds, auth, req))):
                        case Right(_) => complete(StatusCodes.OK)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err)),
                get:
                  path("tags"):
                    onSuccess(rb(EntryService.listTags(ds, auth))): tags =>
                      val body = JsArray(tags.map(JsString(_)).toVector).compactPrint
                      complete(HttpEntity(ContentTypes.`application/json`, body)),
                post:
                  path("tag"):
                    entity(as[TagRequest]): req =>
                      onSuccess(rb(EntryService.tag(ds, auth, req))):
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
                            onSuccess(rb(AdminUserService.save(ds, cfg, auth, req))):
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
                          onSuccess(rb(AdminUserService.getUser(ds, uid))):
                            case Right(m) => complete(m)
                            case Left(err) =>
                              val sc = err.code match
                                case Some("NOT_FOUND") => StatusCodes.NotFound
                                case _ => StatusCodes.BadRequest
                              complete((sc, err)),
                      get:
                        path("getAll"):
                          import JsonFormats.given
                          onSuccess(rb(AdminUserService.listUsers(ds)))(complete(_)),
                      post:
                        path("delete"):
                          entity(as[IdRequest]): req =>
                            onSuccess(rb(AdminUserService.deleteUser(ds, auth, req.id))):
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
                      parameters("format".?, "reset".as[Boolean].?): (fmtOpt, resetOpt) =>
                        val reset = resetOpt.getOrElse(false)
                        val fmt = fmtOpt.map(_.trim.toLowerCase).getOrElse("json")
                        if fmt != "json" && fmt != "logfmt" then
                          complete(
                            (StatusCodes.BadRequest, ApiError("format must be 'json' or 'logfmt'", Some("BAD_REQUEST")))
                          )
                        else
                          onSuccess(rb(AdminUserService.metrics(ds))): snap =>
                            val headers = List(
                              `Cache-Control`(CacheDirectives.`no-store`),
                              RawHeader("X-Content-Type-Options", "nosniff")
                            )
                            respondWithHeaders(headers):
                              if fmt == "logfmt" then
                                complete(
                                  HttpEntity(
                                    ContentTypes.`text/plain(UTF-8)`,
                                    metrics.formatAdminLogfmt(snap.users, snap.feeds, reset)
                                  )
                                )
                              else
                                complete(
                                  HttpEntity(
                                    ContentTypes.`application/json`,
                                    metrics.formatAdminJson(snap.users, snap.feeds, reset)
                                  )
                                )
                )
              )
          )
        )
      ,
      GReaderRoutes.build(ds, greaderSessions, blockingEc)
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

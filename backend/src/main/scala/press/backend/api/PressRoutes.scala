package press.backend.api

import org.apache.pekko.http.scaladsl.marshalling.ToResponseMarshaller
import org.apache.pekko.http.scaladsl.model.ContentTypes
import org.apache.pekko.http.scaladsl.model.HttpCharsets
import org.apache.pekko.http.scaladsl.model.HttpEntity
import org.apache.pekko.http.scaladsl.model.MediaTypes
import org.apache.pekko.http.scaladsl.model.StatusCode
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
import press.backend.api.dto.RegistrationRequest
import press.backend.api.dto.ServerInfo
import press.backend.api.dto.Settings
import press.backend.api.dto.StarRequest
import press.backend.api.dto.SubscribeRequest
import press.backend.api.dto.TagRequest
import press.backend.api.dto.UiEventsTokenResponse
import press.backend.config.AppConfig
import press.backend.repository.jdbc.JdbcUserRepository
import press.backend.repository.jdbc.ResourceId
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
import java.util.UUID
import javax.sql.DataSource
import scala.concurrent.ExecutionContext
import scala.util.Using
import org.slf4j.LoggerFactory
import spray.json.JsArray
import spray.json.JsString

object PressRoutes:
  private val log = LoggerFactory.getLogger(getClass.getName.stripSuffix("$"))
  private val XmlUtf8 = MediaTypes.`application/xml`.toContentType(HttpCharsets.`UTF-8`)

  private def statusForApiError(
      err: ApiError,
      fetchFailureStatus: StatusCode
  ): StatusCode =
    err.code match
      case Some("FORBIDDEN") | Some("FORBIDDEN_ROLE") => StatusCodes.Forbidden
      case Some("NOT_FOUND") => StatusCodes.NotFound
      case Some("CONFLICT") => StatusCodes.Conflict
      case Some("FETCH_FAILED") | Some("PARSE_FAILED") => fetchFailureStatus
      case _ => StatusCodes.BadRequest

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
    def completeEitherWith[A](
        work: => Either[ApiError, A],
        fetchFailureStatus: StatusCode = StatusCodes.BadRequest
    )(onRight: A => Route): Route =
      onSuccess(rb(work)):
        case Right(value) => onRight(value)
        case Left(err) => complete((statusForApiError(err, fetchFailureStatus), err))
    def completeEither[A: ToResponseMarshaller](
        work: => Either[ApiError, A],
        fetchFailureStatus: StatusCode = StatusCodes.BadRequest
    ): Route =
      completeEitherWith(work, fetchFailureStatus)(complete(_))
    def completeUnit(work: => Either[ApiError, Unit]): Route =
      completeEitherWith(work)(_ => complete(StatusCodes.OK))
    def withUuid(raw: String)(inner: UUID => Route): Route =
      ResourceId.parse(raw) match
        case None => complete((StatusCodes.BadRequest, ApiError("invalid id", Some("BAD_REQUEST"))))
        case Some(id) => inner(id)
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
              completeUnit(RegistrationService.run(ds, cfg, req)),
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
                    completeUnit(UserProfileService.deleteOwnAccount(ds, cfg, auth)),
                path("profile"):
                  (get:
                    onSuccess(rb(UserProfileService.get(ds, auth))):
                      case Some(m) => complete(m)
                      case None => complete(StatusCodes.NotFound)
                  ~ post:
                    entity(as[ProfileModificationRequest]): req =>
                      completeEither(UserProfileService.save(ds, cfg, auth, req))),
                requirePasswordCurrent(auth):
                  path("settings"):
                    (get:
                      onSuccess(rb(UserSettingsService.get(ds, auth)))(complete(_))
                    ~ post:
                      entity(as[Settings]): body =>
                        completeUnit(UserSettingsService.save(ds, auth, body)))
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
                      completeEither(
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
                      ),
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
                      completeEitherWith(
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
                      )(xml => complete(HttpEntity(XmlUtf8, xml))),
                get:
                  path("unreadCount"):
                    onSuccess(rb(CategoryService.unreadCounts(ds, auth)))(complete(_)),
                post:
                  path("mark"):
                    entity(as[MarkRequest]): req =>
                      completeUnit(CategoryService.mark(ds, auth, req)),
                post:
                  path("add"):
                    entity(as[AddCategoryRequest]): req =>
                      completeEither(CategoryService.addCategory(ds, auth, req)),
                post:
                  path("delete"):
                    entity(as[IdRequest]): req =>
                      withUuid(req.id): cid =>
                        completeUnit(CategoryService.deleteCategory(ds, auth, cid)),
                post:
                  path("modify"):
                    entity(as[CategoryModificationRequest]): req =>
                      completeUnit(CategoryService.modifyCategory(ds, auth, req)),
                post:
                  path("collapse"):
                    entity(as[CollapseRequest]): req =>
                      completeUnit(CategoryService.collapseCategory(ds, auth, req))
              ),
            pathPrefix("feed"):
              concat(
                post:
                  path("fetch"):
                    entity(as[FeedInfoRequest]): req =>
                      completeEither(FeedService.fetchInfo(req, cfg.maxFeedFetchBytes), StatusCodes.InternalServerError),
                post:
                  path("subscribe"):
                    entity(as[SubscribeRequest]): req =>
                      completeEither(
                        FeedService.subscribe(ds, auth, req, cfg.maxFeedFetchBytes),
                        StatusCodes.ServiceUnavailable
                      ),
                post:
                  path("unsubscribe"):
                    entity(as[IdRequest]): req =>
                      withUuid(req.id): sid =>
                        completeUnit(FeedService.unsubscribe(ds, auth, sid)),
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
                      withUuid(id): subId =>
                        completeEither(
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
                        ),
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
                      withUuid(id): subId =>
                        completeEitherWith(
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
                        )(xml => complete(HttpEntity(XmlUtf8, xml))),
                get:
                  path("refreshAll"):
                    completeUnit(FeedService.refreshAll(ds, auth, cfg.maxFeedFetchBytes)),
                get:
                  path("refresh"):
                    parameters("id"): id =>
                      withUuid(id): subId =>
                        completeUnit(FeedService.refreshOne(ds, auth, subId, cfg.maxFeedFetchBytes)),
                get:
                  path("favicon" / Segment): raw =>
                    withUuid(raw): sid =>
                      completeEitherWith(FeedService.faviconPng(ds, auth, sid)): bytes =>
                        complete(HttpEntity(MediaTypes.`image/png`, bytes)),
                get:
                  path("export"):
                    onSuccess(rb(OpmlService.exportOpml(ds, auth))): xml =>
                      complete(HttpEntity(XmlUtf8, xml)),
                post:
                  path("import"):
                    fileUpload("file"): (_, src) =>
                      onSuccess(src.runFold(ByteString.empty)(_ ++ _)): bs =>
                        completeUnit(OpmlService.importOpml(ds, auth, bs.toArray)),
                get:
                  path("get" / Segment): raw =>
                    withUuid(raw): subId =>
                      completeEither(FeedService.getSubscription(ds, auth, subId)),
                post:
                  path("modify"):
                    entity(as[FeedModificationRequest]): req =>
                      completeUnit(FeedService.modify(ds, auth, req, cfg.maxFeedFetchBytes)),
                post:
                  path("mark"):
                    entity(as[MarkRequest]): req =>
                      completeUnit(FeedService.markFeed(ds, auth, req))
              ),
            pathPrefix("entry"):
              concat(
                get:
                  path("get"):
                    parameters("id")((id: String) => completeEither(EntryService.getEntry(ds, auth, id))),
                post:
                  path("mark"):
                    entity(as[MarkRequest]): req =>
                      completeUnit(EntryService.mark(ds, auth, req)),
                post:
                  path("markMultiple"):
                    entity(as[MultipleMarkRequest]): req =>
                      completeUnit(EntryService.markMultiple(ds, auth, req)),
                post:
                  path("star"):
                    entity(as[StarRequest]): req =>
                      completeUnit(EntryService.star(ds, auth, req)),
                get:
                  path("tags"):
                    onSuccess(rb(EntryService.listTags(ds, auth))): tags =>
                      val body = JsArray(tags.map(JsString(_)).toVector).compactPrint
                      complete(HttpEntity(ContentTypes.`application/json`, body)),
                post:
                  path("tag"):
                    entity(as[TagRequest]): req =>
                      completeUnit(EntryService.tag(ds, auth, req))
              ),
            pathPrefix("admin"):
              authorize(auth.isAdmin):
                concat(
                  pathPrefix("user"):
                    concat(
                      post:
                        path("save"):
                          entity(as[AdminSaveUserRequest]): req =>
                            completeEither(AdminUserService.save(ds, cfg, auth, req)),
                      get:
                        path("get" / Segment): raw =>
                          withUuid(raw): uid =>
                            completeEither(AdminUserService.getUser(ds, uid)),
                      get:
                        path("getAll"):
                          onSuccess(rb(AdminUserService.listUsers(ds)))(complete(_)),
                      post:
                        path("delete"):
                          entity(as[IdRequest]): req =>
                            withUuid(req.id): uid =>
                              completeUnit(AdminUserService.deleteUser(ds, auth, uid))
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

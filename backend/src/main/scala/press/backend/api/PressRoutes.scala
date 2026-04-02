package press.backend.api

import org.apache.pekko.http.scaladsl.model.StatusCodes
import org.apache.pekko.http.scaladsl.server.Directives.*
import org.apache.pekko.http.scaladsl.server.Route
import press.backend.api.dto.AddCategoryRequest
import press.backend.api.dto.CategoryModificationRequest
import press.backend.api.dto.CollapseRequest
import press.backend.api.dto.IdRequest
import press.backend.api.dto.InitialSetupRequest
import press.backend.api.dto.MarkRequest
import press.backend.api.dto.ProfileModificationRequest
import press.backend.api.dto.RegistrationRequest
import press.backend.api.dto.ServerInfo
import press.backend.api.dto.Settings
import press.backend.config.AppConfig
import press.backend.repository.jdbc.JdbcUserRepository
import press.backend.service.CategoryService
import press.backend.service.InitialSetupService
import press.backend.service.RegistrationService
import press.backend.service.UserProfileService
import press.backend.service.UserSettingsService
import javax.sql.DataSource
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.blocking
import scala.util.Using

object PressRoutes:
  def build(ds: DataSource, cfg: AppConfig)(using ExecutionContext): Route =
    import JsonFormats.given
    pathPrefix("rest"):
      concat(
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
                case Left(err) => complete((StatusCodes.BadRequest, err)),
        post:
          path("user" / "register"):
            entity(as[RegistrationRequest]): req =>
              onSuccess(Future(blocking(RegistrationService.run(ds, cfg, req)))):
                case Right(_) => complete(StatusCodes.OK)
                case Left(err) => complete((StatusCodes.BadRequest, err)),
        AuthDirectives.authenticatePress(ds): (auth: AuthUser) =>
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
                      "tag".?
                    ): (id, readType, newerThan, offset, limit, order, keywords, excl, tag) =>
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
                              tag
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
            pathPrefix("user"):
              concat(
                path("settings"):
                  (get:
                    onSuccess(Future(blocking(UserSettingsService.get(ds, auth))))(complete(_))
                  ~ post:
                    entity(as[Settings]): body =>
                      onSuccess(Future(blocking(UserSettingsService.save(ds, auth, body)))):
                        case Right(_) => complete(StatusCodes.OK)
                        case Left(err) => complete((StatusCodes.BadRequest, err))),
                path("profile"):
                  (get:
                    onSuccess(Future(blocking(UserProfileService.get(ds, auth)))):
                      case Some(m) => complete(m)
                      case None => complete(StatusCodes.NotFound)
                  ~ post:
                    entity(as[ProfileModificationRequest]): req =>
                      onSuccess(Future(blocking(UserProfileService.save(ds, cfg, auth, req)))):
                        case Right(_) => complete(StatusCodes.OK)
                        case Left(err) =>
                          val sc = err.code match
                            case Some("NOT_FOUND") => StatusCodes.NotFound
                            case _ => StatusCodes.BadRequest
                          complete((sc, err)))
              )
          )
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
      treeReloadInterval = 0L,
      forceRefreshCooldownDuration = 0L,
      initialSetupRequired = initialSetupRequired,
      minimumPasswordLength = cfg.minimumPasswordLength,
      pushNotificationsEnabled = false
    )

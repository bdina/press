package press.backend.service

import press.backend.api.AuthUser
import press.backend.api.dto.AdminMetricsSnapshot
import press.backend.api.dto.AdminSaveUserRequest
import press.backend.api.dto.ApiError
import press.backend.api.dto.UserModel
import press.backend.config.AppConfig
import press.backend.greader.GReaderSessionStore
import press.backend.realtime.UiUpdateNotifier
import press.backend.repository.jdbc.JdbcUserRepository
import press.backend.repository.jdbc.JdbcUserSettingsRepository
import press.backend.repository.jdbc.ResourceId
import press.backend.security.Passwords
import java.util.UUID
import javax.sql.DataSource
import org.slf4j.LoggerFactory
import scala.util.Using

object AdminUserService:
  private val log = LoggerFactory.getLogger(getClass.getName.stripSuffix("$"))
  def save(
    ds: DataSource,
    cfg: AppConfig,
    auth: AuthUser,
    req: AdminSaveUserRequest
  ): Either[ApiError, UUID] =
    val name = req.name.trim
    val targetIdOrErr: Either[ApiError, Option[UUID]] = req.id match
      case None => Right(None)
      case Some(raw) =>
        ResourceId.parse(raw).toRight(ApiError("invalid id", Some("BAD_REQUEST"))).map(Some(_))
    if name.isEmpty then Left(ApiError("name is required", Some("VALIDATION")))
    else
      targetIdOrErr.flatMap: targetIdOpt =>
        GReaderSessionStore.ensureUsernameCompatibleWithReaderApi(name).flatMap: _ =>
          Using.resource(ds.getConnection): c =>
            c.setAutoCommit(false)
            try
              val result = targetIdOpt match
                case None =>
                  val pw = req.password.getOrElse("")
                  if pw.length < cfg.minimumPasswordLength then
                    Left(
                      ApiError(
                        s"password must be at least ${cfg.minimumPasswordLength} characters",
                        Some("VALIDATION")
                      )
                    )
                  else if cfg.emailAddressRequired && req.email.forall(_.trim.isEmpty) then
                    Left(ApiError("email is required", Some("VALIDATION")))
                  else
                    val em = req.email.map(_.trim).filter(_.nonEmpty)
                    val enabled = req.enabled.getOrElse(true)
                    val admin = req.admin.getOrElse(false)
                    if JdbcUserRepository.nameTakenByOther(c, name, None) then
                      Left(ApiError("name already taken", Some("CONFLICT")))
                    else if em.exists(e => JdbcUserRepository.emailTakenByOther(c, e, None)) then
                      Left(ApiError("email already taken", Some("CONFLICT")))
                    else
                      val fullNameOpt =
                        req.fullName.flatMap(_.flatMap(s => Option(s.trim).filter(_.nonEmpty)))
                      val idOpt =
                        try
                          val (h, s) = Passwords.hash(pw)
                          Some(JdbcUserRepository.insertUser(c, name, em, h, s, fullNameOpt))
                        catch case _: java.sql.SQLException => None
                      idOpt match
                        case None => Left(ApiError("name already taken", Some("CONFLICT")))
                        case Some(id) =>
                          JdbcUserRepository.insertRole(c, id, "USER")
                          if admin then JdbcUserRepository.insertRole(c, id, "ADMIN")
                          JdbcUserSettingsRepository.insertDefaults(c, id)
                          JdbcUserRepository.setApiKey(c, id, Some(UUID.randomUUID.toString))
                          if !enabled then JdbcUserRepository.updateUserIdentity(c, id, name, em, disabled = true)
                          Right(id)
                case Some(targetId) =>
                  JdbcUserRepository.findById(c, targetId) match
                    case None => Left(ApiError("user not found", Some("NOT_FOUND")))
                    case Some(row) =>
                      val wantAdmin = req.admin.getOrElse(JdbcUserRepository.isAdmin(c, targetId))
                      if auth.userId == targetId && !wantAdmin then
                        Left(ApiError("cannot remove your own admin role", Some("FORBIDDEN_ROLE")))
                      else if JdbcUserRepository.isAdmin(c, targetId) && !wantAdmin &&
                        JdbcUserRepository.countAdminUsers(c) <= 1
                      then Left(ApiError("cannot remove the last admin", Some("FORBIDDEN_ROLE")))
                      else if JdbcUserRepository.nameTakenByOther(c, name, Some(targetId)) then
                        Left(ApiError("name already taken", Some("CONFLICT")))
                      else
                        val newEmail = req.email match
                          case None => row.email
                          case Some(raw) => Option(raw.trim).filter(_.nonEmpty)
                        if newEmail.exists(e => JdbcUserRepository.emailTakenByOther(c, e, Some(targetId))) then
                          Left(ApiError("email already taken", Some("CONFLICT")))
                        else
                          val disabled = !req.enabled.getOrElse(!row.disabled)
                          JdbcUserRepository.updateUserIdentity(c, targetId, name, newEmail, disabled)
                          val pwStep = req.password.filter(_.nonEmpty) match
                            case None => Right(())
                            case Some(pw) =>
                              if pw.length < cfg.minimumPasswordLength then
                                Left(
                                  ApiError(
                                    s"password must be at least ${cfg.minimumPasswordLength} characters",
                                    Some("VALIDATION")
                                  )
                                )
                              else
                                val (h, salt) = Passwords.hash(pw)
                                JdbcUserRepository.updatePassword(c, targetId, h, salt)
                                Right(())
                          pwStep match
                            case Left(e) => Left(e)
                            case Right(_) =>
                              JdbcUserRepository.setUserAdmin(c, targetId, wantAdmin)
                              req.fullName.foreach: fo =>
                                JdbcUserRepository.updateFullName(
                                  c,
                                  targetId,
                                  fo.flatMap(s => Option(s.trim).filter(_.nonEmpty))
                                )
                              if req.expirePassword.getOrElse(false) then
                                JdbcUserRepository.setPasswordChangeRequired(c, targetId, true)
                              Right(targetId)
              result match
                case Left(e) =>
                  c.rollback()
                  Left(e)
                case Right(id) =>
                  c.commit()
                  press.backend.cache.PressCache.current.invalidateUser(id)
                  if targetIdOpt.isDefined then UiUpdateNotifier.revokeTokensForUser(id)
                  val action = if targetIdOpt.isEmpty then "user.create" else "user.update"
                  log.info(
                    "audit admin action={} actorUserId={} targetUserId={}",
                    action,
                    auth.userId.toString,
                    id.toString
                  )
                  Right(id)
            catch
              case e: Exception =>
                c.rollback()
                throw e

  def getUser(ds: DataSource, userId: UUID): Either[ApiError, UserModel] =
    Using.resource(ds.getConnection): c =>
      JdbcUserRepository.loadUserModel(c, userId).toRight(ApiError("user not found", Some("NOT_FOUND")))

  def listUsers(ds: DataSource): List[UserModel] =
    Using.resource(ds.getConnection): c =>
      JdbcUserRepository.listAllUserModels(c)

  def deleteUser(ds: DataSource, auth: AuthUser, userId: UUID): Either[ApiError, Unit] =
    if auth.userId == userId then Left(ApiError("cannot delete yourself", Some("FORBIDDEN_ROLE")))
    else
      Using.resource(ds.getConnection): c =>
        if JdbcUserRepository.deletePressUser(c, userId) then
          press.backend.cache.PressCache.current.invalidateUser(userId)
          UiUpdateNotifier.revokeTokensForUser(userId)
          log.info(
            "audit admin action={} actorUserId={} targetUserId={}",
            "user.delete",
            auth.userId.toString,
            userId.toString
          )
          Right(())
        else Left(ApiError("user not found", Some("NOT_FOUND")))

  def metrics(ds: DataSource): AdminMetricsSnapshot =
    Using.resource(ds.getConnection): c =>
      val (users, feeds) = JdbcUserRepository.adminMetricCounts(c)
      AdminMetricsSnapshot(users = users, feeds = feeds)

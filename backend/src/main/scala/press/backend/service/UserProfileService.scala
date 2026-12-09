package press.backend.service

import java.util.UUID
import press.backend.api.AuthUser
import press.backend.api.dto.ApiError
import press.backend.api.dto.ProfileModificationRequest
import press.backend.api.dto.ProfileSaveResponse
import press.backend.api.dto.UserModel
import press.backend.config.AppConfig
import press.backend.realtime.UiUpdateNotifier
import press.backend.repository.jdbc.JdbcUserRepository
import press.backend.security.Passwords
import press.backend.security.Secrets
import javax.sql.DataSource
import org.slf4j.LoggerFactory
import scala.util.Using
import scala.util.boundary
import scala.util.boundary.break

object UserProfileService:
  private val log = LoggerFactory.getLogger(getClass.getName.stripSuffix("$"))
  def get(ds: DataSource, auth: AuthUser): Option[UserModel] =
    Using.resource(ds.getConnection): c =>
      JdbcUserRepository.loadUserModel(c, auth.userId).map: m =>
        m.apiKey.filter(_.nonEmpty) match
          case Some(_) => m
          case None =>
            val k = UUID.randomUUID.toString
            JdbcUserRepository.setApiKey(c, auth.userId, Some(k))
            m.copy(apiKey = Some(k))

  def save(
    ds: DataSource,
    cfg: AppConfig,
    auth: AuthUser,
    req: ProfileModificationRequest
  ): Either[ApiError, ProfileSaveResponse] =
    boundary:
      req.newPassword.filter(_.nonEmpty).foreach: p =>
        if p.length < cfg.minimumPasswordLength then
          break(
            Left(
              ApiError(
                s"password must be at least ${cfg.minimumPasswordLength} characters",
                Some("VALIDATION")
              )
            )
          )
      val clearRap = req.clearReaderApiPassword.getOrElse(false)
      val genRap = req.generateReaderApiPassword.getOrElse(false)
      if clearRap && genRap then
        break(
          Left(
            ApiError(
              "cannot clear and generate reader API password in the same request",
              Some("VALIDATION")
            )
          )
        )
      Using.resource(ds.getConnection): c =>
        c.setAutoCommit(false)
        try
          var generatedPlain: Option[String] = None
          JdbcUserRepository.findById(c, auth.userId) match
            case None =>
              c.rollback()
              Left(ApiError("user not found", Some("NOT_FOUND")))
            case Some(u) =>
              if !Passwords.verify(req.currentPassword, u.passwordHash, u.salt) then
                c.rollback()
                Left(ApiError("current password is incorrect", Some("AUTH")))
              else
                req.email match
                  case Some(em) =>
                    val trimmed = em.trim
                    if trimmed.nonEmpty && JdbcUserRepository.emailTakenByOther(c, trimmed, Some(auth.userId)) then
                      c.rollback()
                      break(Left(ApiError("email already in use", Some("VALIDATION"))))
                    JdbcUserRepository.updateEmail(c, auth.userId, Option.when(trimmed.nonEmpty)(trimmed))
                  case None => ()
                req.newPassword.filter(_.nonEmpty).foreach: p =>
                  val (h, s) = Passwords.hash(p)
                  JdbcUserRepository.updatePassword(c, auth.userId, h, s)
                if req.newApiKey.getOrElse(false) then
                  JdbcUserRepository.setApiKey(c, auth.userId, Some(UUID.randomUUID.toString))
                if clearRap then
                  JdbcUserRepository.clearReaderApiPassword(c, auth.userId)
                if genRap then
                  val plain = Secrets.readerApiPassword()
                  val (h, s) = Passwords.hash(plain)
                  JdbcUserRepository.setReaderApiPassword(c, auth.userId, h, s)
                  generatedPlain = Some(plain)
                c.commit()
                press.backend.cache.PressCache.current.invalidateUserAuth(auth.userId)
                UiUpdateNotifier.revokeTokensForUser(auth.userId)
                Right(ProfileSaveResponse(generatedPlain))
        catch
          case e: Exception =>
            c.rollback()
            throw e

  def deleteOwnAccount(ds: DataSource, cfg: AppConfig, auth: AuthUser): Either[ApiError, Unit] =
    Using.resource(ds.getConnection): c =>
      JdbcUserRepository.findById(c, auth.userId) match
        case None => Left(ApiError("user not found", Some("NOT_FOUND")))
        case Some(u) =>
          cfg.demoAccountName match
            case Some(demo) if cfg.demoAccountEnabled && u.name == demo =>
              Left(ApiError("cannot delete demo account", Some("FORBIDDEN")))
            case _ =>
              if JdbcUserRepository.isAdmin(c, auth.userId) && JdbcUserRepository.countAdminUsers(c) <= 1 then
                Left(ApiError("cannot delete the last admin", Some("FORBIDDEN")))
              else if JdbcUserRepository.deletePressUser(c, auth.userId) then
                press.backend.cache.PressCache.current.invalidateUser(auth.userId)
                UiUpdateNotifier.revokeTokensForUser(auth.userId)
                log.info("userDeletedOwnAccount userId={}", auth.userId.toString)
                Right(())
              else Left(ApiError("user not found", Some("NOT_FOUND")))

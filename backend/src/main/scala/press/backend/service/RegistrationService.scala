package press.backend.service

import press.backend.api.dto.ApiError
import press.backend.api.dto.RegistrationRequest
import press.backend.config.AppConfig
import press.backend.greader.GReaderSessionStore
import press.backend.repository.jdbc.JdbcUserRepository
import press.backend.repository.jdbc.JdbcUserSettingsRepository
import press.backend.security.Passwords
import java.util.UUID
import javax.sql.DataSource
import org.slf4j.LoggerFactory
import scala.util.Using

object RegistrationService:
  private val log = LoggerFactory.getLogger(getClass.getName.stripSuffix("$"))
  def run(ds: DataSource, cfg: AppConfig, req: RegistrationRequest): Either[ApiError, Unit] =
    if !cfg.allowRegistrations then
      return Left(ApiError("registrations are disabled", Some("REGISTRATIONS_DISABLED")))
    val n = req.name.trim
    val pw = req.password
    val em = req.email.trim
    if n.isEmpty then return Left(ApiError("name is required", Some("VALIDATION")))
    GReaderSessionStore.ensureUsernameCompatibleWithReaderApi(n) match
      case Left(e) => return Left(e)
      case Right(()) => ()
    if pw.length < cfg.minimumPasswordLength then
      return Left(ApiError(s"password must be at least ${cfg.minimumPasswordLength} characters", Some("VALIDATION")))
    if cfg.emailAddressRequired && em.isEmpty then
      return Left(ApiError("email is required", Some("VALIDATION")))
    Using.resource(ds.getConnection): c =>
      c.setAutoCommit(false)
      try
        if JdbcUserRepository.countUsers(c) == 0 then
          c.rollback()
          Left(ApiError("use initial setup first", Some("INITIAL_SETUP_REQUIRED")))
        else
          val (h, s) = Passwords.hash(pw)
          val idOpt =
            try Some(JdbcUserRepository.insertUser(c, n, Option.when(em.nonEmpty)(em), h, s))
            catch case _: java.sql.SQLException => None
          idOpt match
            case None =>
              c.rollback()
              Left(ApiError("name already taken", Some("VALIDATION")))
            case Some(id) =>
              JdbcUserRepository.insertRole(c, id, "USER")
              JdbcUserSettingsRepository.insertDefaults(c, id)
              JdbcUserRepository.setApiKey(c, id, Some(UUID.randomUUID.toString))
              c.commit()
              log.info("userRegistered userId={}", id.toString)
              Right(())
      catch
        case e: Exception =>
          c.rollback()
          throw e

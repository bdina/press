package press.backend.service

import press.backend.api.dto.ApiError
import press.backend.api.dto.InitialSetupRequest
import press.backend.config.AppConfig
import press.backend.greader.GReaderSessionStore
import press.backend.repository.jdbc.JdbcUserRepository
import press.backend.repository.jdbc.JdbcUserSettingsRepository
import press.backend.security.Passwords
import java.util.UUID
import javax.sql.DataSource
import org.slf4j.LoggerFactory
import scala.util.Using

object InitialSetupService:
  private val log = LoggerFactory.getLogger(getClass.getName.stripSuffix("$"))
  def run(ds: DataSource, cfg: AppConfig, req: InitialSetupRequest): Either[ApiError, Unit] =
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
        if JdbcUserRepository.countUsers(c) > 0 then
          c.rollback()
          Left(ApiError("Initial setup has already been completed", Some("SETUP_DONE")))
        else
          val (h, s) = Passwords.hash(pw)
          val id = JdbcUserRepository.insertUser(c, n, Option.when(em.nonEmpty)(em), h, s)
          JdbcUserRepository.insertRole(c, id, "ADMIN")
          JdbcUserRepository.insertRole(c, id, "USER")
          JdbcUserSettingsRepository.insertDefaults(c, id)
          JdbcUserRepository.setApiKey(c, id, Some(UUID.randomUUID.toString))
          c.commit()
          log.info("initialSetupCompleted userId={}", java.lang.Long.valueOf(id))
          Right(())
      catch
        case e: Exception =>
          c.rollback()
          throw e

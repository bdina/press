package press.backend.api

import org.apache.pekko.http.scaladsl.model.headers.*
import org.apache.pekko.http.scaladsl.server.AuthenticationFailedRejection
import org.apache.pekko.http.scaladsl.server.AuthenticationFailedRejection.CredentialsMissing
import org.apache.pekko.http.scaladsl.server.AuthenticationFailedRejection.CredentialsRejected
import org.apache.pekko.http.scaladsl.server.Directive1
import org.apache.pekko.http.scaladsl.server.Directives.*
import org.apache.pekko.http.scaladsl.server.directives.FutureDirectives.onSuccess
import org.apache.pekko.http.scaladsl.server.directives.HeaderDirectives.optionalHeaderValueByName
import press.backend.repository.jdbc.JdbcUserRepository
import press.backend.security.Passwords
import javax.sql.DataSource
import org.slf4j.LoggerFactory
import scala.concurrent.ExecutionContext
import scala.util.Using

object AuthDirectives:
  private val log = LoggerFactory.getLogger(getClass.getName.stripSuffix("$"))

  def authenticatePress(ds: DataSource, blockingEc: ExecutionContext): Directive1[AuthUser] =
    optionalHeaderValueByName("X-Press-Api-Key").flatMap:
      case Some(raw) =>
        val k = raw.trim
        if k.isEmpty then
          log.warn("authFailure reason={}", "empty_api_key")
          reject(AuthenticationFailedRejection(CredentialsRejected, HttpChallenges.basic("press")))
        else
          onSuccess(RouteBlocking.run(apiKeyAuth(ds, k))(using blockingEc)).flatMap:
            case Some(u) =>
              log.info("authSuccess userId={} method={}", java.lang.Long.valueOf(u.userId), "api_key")
              provide(u)
            case None =>
              log.warn("authFailure reason={}", "invalid_api_key")
              reject(AuthenticationFailedRejection(CredentialsRejected, HttpChallenges.basic("press")))
      case None =>
        extractCredentials.flatMap:
          case Some(BasicHttpCredentials(username, password)) =>
            onSuccess(RouteBlocking.run(basicAuth(ds, username, password))(using blockingEc)).flatMap:
              case Some(u) =>
                log.info("authSuccess userId={} method={}", java.lang.Long.valueOf(u.userId), "basic")
                provide(u)
              case None =>
                log.warn("authFailure reason={}", "invalid_basic_credentials")
                reject(AuthenticationFailedRejection(CredentialsRejected, HttpChallenges.basic("press")))
          case _ =>
            log.warn("authFailure reason={}", "missing_credentials")
            reject(AuthenticationFailedRejection(CredentialsMissing, HttpChallenges.basic("press")))

  private def apiKeyAuth(ds: DataSource, key: String): Option[AuthUser] =
    Using.resource(ds.getConnection): c =>
      JdbcUserRepository.findByApiKey(c, key).filter(!_.disabled).map: row =>
        AuthUser(
          row.id,
          row.name,
          JdbcUserRepository.isAdmin(c, row.id),
          row.passwordChangeRequired
        )

  private def basicAuth(ds: DataSource, username: String, password: String): Option[AuthUser] =
    if username.trim.isEmpty then None
    else
      Using.resource(ds.getConnection): c =>
        JdbcUserRepository.findByName(c, username).filter(!_.disabled).flatMap: row =>
          if Passwords.verify(password, row.passwordHash, row.salt) then
            Some(
              AuthUser(
                row.id,
                row.name,
                JdbcUserRepository.isAdmin(c, row.id),
                row.passwordChangeRequired
              )
            )
          else None

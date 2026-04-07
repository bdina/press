package press.backend.greader

import press.backend.api.dto.ApiError

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

final class GReaderSessionStore(ttlMs: Long):
  private final case class Sess(userId: Long, var actionToken: String, createdAt: Long):
    def expired: Boolean =
      System.currentTimeMillis - createdAt > ttlMs

  private val byAuthKey = ConcurrentHashMap[String, Sess]()

  def createSession(userId: Long, username: String): String =
    val secret = UUID.randomUUID().toString.replace("-", "")
    val key = s"${username.trim}${GReaderSessionStore.AuthKeyPartSeparator}$secret"
    byAuthKey.put(key, Sess(userId, "", System.currentTimeMillis))
    key

  def userIdForAuth(headerValue: String): Option[Long] =
    val v0 = headerValue.trim
    val v =
      val low = v0.toLowerCase
      val p = "googlelogin auth="
      if low.startsWith(p) then v0.substring(p.length).trim
      else v0
    def lookup(key: String): Option[Long] =
      Option(byAuthKey.get(key)).filter(!_.expired).map(_.userId)
    lookup(v).orElse:
      if v.contains('/') && !v.contains('|') then lookup(v.replace('/', '|'))
      else None

  def mintActionToken(authKey: String): Option[String] =
    Option(byAuthKey.get(authKey)).filter(!_.expired) match
      case None => None
      case Some(s) =>
        val t = UUID.randomUUID().toString.replace("-", "") + "ZZZZZZZZZZZZZZZZZ"
        s.actionToken = t
        Some(t)

  def validActionToken(authKey: String, t: String): Boolean =
    t.nonEmpty && Option(byAuthKey.get(authKey)).filter(!_.expired).exists(_.actionToken == t)

object GReaderSessionStore:
  val AuthKeyPartSeparator: Char = '|'
  val defaultTtlMs: Long = 30L * 24 * 3600 * 1000

  def ensureUsernameCompatibleWithReaderApi(username: String): Either[ApiError, Unit] =
    if username.indexOf(AuthKeyPartSeparator) >= 0 || username.indexOf('/') >= 0 then
      Left(
        ApiError(
          "name must not contain '|' or '/' (required for NetNewsWire / Reader API token)",
          Some("VALIDATION")
        )
      )
    else Right(())

  def create(): GReaderSessionStore = new GReaderSessionStore(defaultTtlMs)

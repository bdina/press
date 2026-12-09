package press.backend.greader

import press.backend.api.dto.ApiError
import press.backend.repository.jdbc.ResourceId

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID
import javax.sql.DataSource
import scala.util.Using

final class GReaderSessionStore(ds: DataSource, ttlMs: Long):

  def createSession(userId: UUID, username: String): String =
    val secret = UUID.randomUUID().toString.replace("-", "")
    val key = s"${username.trim}${GReaderSessionStore.AuthKeyPartSeparator}$secret"
    val now = System.currentTimeMillis
    Using.resource(ds.getConnection): c =>
      c.setAutoCommit(false)
      try
        Using.resource(
          c.prepareStatement(
            "DELETE FROM greader_session WHERE user_id = ? AND ? - created_at > ?"
          )
        ): st =>
          ResourceId.setUuid(st, 1, userId)
          st.setLong(2, now)
          st.setLong(3, ttlMs)
          (st.executeUpdate(): Unit)
        Using.resource(
          c.prepareStatement(
            "INSERT INTO greader_session (auth_key, user_id, created_at, action_token) VALUES (?,?,?,NULL)"
          )
        ): st =>
          st.setString(1, key)
          ResourceId.setUuid(st, 2, userId)
          st.setLong(3, now)
          (st.executeUpdate(): Unit)
        c.commit()
        key
      catch
        case e: Exception =>
          c.rollback()
          throw e

  def userIdForAuth(headerValue: String): Option[(UUID, String)] =
    val v0 = headerValue.trim
    val v =
      val low = v0.toLowerCase
      val p = "googlelogin auth="
      if low.startsWith(p) then v0.substring(p.length).trim
      else v0
    def lookupKey(lookup: String): Option[(UUID, String)] =
      Using.resource(ds.getConnection): c =>
        Using.resource(
          c.prepareStatement("SELECT user_id, created_at, auth_key FROM greader_session WHERE auth_key = ?")
        ): st =>
          st.setString(1, lookup)
          Using.resource(st.executeQuery()): rs =>
            if !rs.next() then None
            else
              val uid = ResourceId.getUuid(rs, 1)
              val created = rs.getLong(2)
              val canonicalKey = rs.getString(3)
              val now = System.currentTimeMillis
              if now - created > ttlMs then
                Using.resource(c.prepareStatement("DELETE FROM greader_session WHERE auth_key = ?")): del =>
                  del.setString(1, canonicalKey)
                  (del.executeUpdate(): Unit)
                None
              else Some((uid, canonicalKey))
    lookupKey(v).orElse:
      if v.contains('/') && !v.contains('|') then lookupKey(v.replace('/', '|'))
      else None

  def mintActionToken(authKey: String): Option[String] =
    Using.resource(ds.getConnection): c =>
      Using.resource(
        c.prepareStatement("SELECT created_at FROM greader_session WHERE auth_key = ?")
      ): st =>
        st.setString(1, authKey)
        Using.resource(st.executeQuery()): rs =>
          if !rs.next() then None
          else
            val created = rs.getLong(1)
            if System.currentTimeMillis - created > ttlMs then None
            else
              val t = GReaderSessionStore.freshRssStyleActionToken(authKey)
              Using.resource(
                c.prepareStatement("UPDATE greader_session SET action_token = ? WHERE auth_key = ?")
              ): up =>
                up.setString(1, t)
                up.setString(2, authKey)
                (up.executeUpdate(): Unit)
              Some(t)

  def validActionToken(authKey: String, t: String): Boolean =
    val trimmed = t.trim
    if trimmed.isEmpty then false
    else
      Using.resource(ds.getConnection): c =>
        Using.resource(
          c.prepareStatement("SELECT action_token, created_at FROM greader_session WHERE auth_key = ?")
        ): st =>
          st.setString(1, authKey)
          Using.resource(st.executeQuery()): rs =>
            if !rs.next() then false
            else
              val at = Option(rs.getString(1)).map(_.trim).getOrElse("")
              val created = rs.getLong(2)
              val expired = System.currentTimeMillis - created > ttlMs
              !expired && at == trimmed

object GReaderSessionStore:
  val AuthKeyPartSeparator: Char = '|'
  val defaultTtlMs: Long = 30L * 24 * 3600 * 1000
  val actionTokenWireLength: Int = 57

  def freshRssStyleActionToken(authKey: String): String =
    val md = MessageDigest.getInstance("SHA-1")
    val noise = s"$authKey:${System.currentTimeMillis()}:${UUID.randomUUID()}"
    val hex = md.digest(noise.getBytes(StandardCharsets.UTF_8)).map(b => f"${b & 0xff}%02x").mkString
    val pad = "Z" * 17
    (hex + pad).take(actionTokenWireLength)

  def ensureUsernameCompatibleWithReaderApi(username: String): Either[ApiError, Unit] =
    if username.indexOf(AuthKeyPartSeparator) >= 0 || username.indexOf('/') >= 0 then
      Left(
        ApiError(
          "name must not contain '|' or '/' (required for NetNewsWire / Reader API token)",
          Some("VALIDATION")
        )
      )
    else Right(())

  def create(ds: DataSource): GReaderSessionStore = new GReaderSessionStore(ds, defaultTtlMs)

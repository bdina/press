package press.backend.repository.jdbc

import java.sql.Connection
import java.sql.Statement
import java.sql.Timestamp
import java.sql.Types
import java.time.ZoneOffset
import press.backend.api.dto.UserModel
import scala.util.Using

object JdbcUserRepository:
  final case class StoredUserAuth(
    id: Long,
    name: String,
    email: Option[String],
    passwordHash: Array[Byte],
    salt: Array[Byte],
    apiKey: Option[String],
    disabled: Boolean
  )

  def countUsers(c: Connection): Long =
    Using.resource(c.createStatement()): st =>
      Using.resource(st.executeQuery("SELECT COUNT(*) FROM press_user")): rs =>
        rs.next()
        rs.getLong(1)

  def insertUser(c: Connection, name: String, email: Option[String], hash: Array[Byte], salt: Array[Byte]): Long =
    Using.resource(
      c.prepareStatement(
        "INSERT INTO press_user (name, email, password_hash, salt) VALUES (?, ?, ?, ?)",
        Statement.RETURN_GENERATED_KEYS
      )
    ): st =>
      st.setString(1, name)
      email match
        case Some(e) => st.setString(2, e)
        case None => st.setNull(2, Types.VARCHAR)
      st.setBytes(3, hash)
      st.setBytes(4, salt)
      st.executeUpdate()
      Using.resource(st.getGeneratedKeys): keys =>
        keys.next()
        keys.getLong(1)

  def insertRole(c: Connection, userId: Long, role: String): Unit =
    Using.resource(c.prepareStatement("INSERT INTO user_role (user_id, role) VALUES (?, ?)")): st =>
      st.setLong(1, userId)
      st.setString(2, role)
      (st.executeUpdate(): Unit)

  def findById(c: Connection, userId: Long): Option[StoredUserAuth] =
    Using.resource(
      c.prepareStatement(
        """SELECT id, name, email, password_hash, salt, api_key, disabled FROM press_user WHERE id = ?"""
      )
    ): st =>
      st.setLong(1, userId)
      Using.resource(st.executeQuery()): rs =>
        Option.when(rs.next())(readAuthRow(rs))

  def findByName(c: Connection, name: String): Option[StoredUserAuth] =
    Using.resource(
      c.prepareStatement(
        """SELECT id, name, email, password_hash, salt, api_key, disabled FROM press_user WHERE name = ?"""
      )
    ): st =>
      st.setString(1, name)
      Using.resource(st.executeQuery()): rs =>
        Option.when(rs.next())(readAuthRow(rs))

  def findByApiKey(c: Connection, apiKey: String): Option[StoredUserAuth] =
    Using.resource(
      c.prepareStatement(
        """SELECT id, name, email, password_hash, salt, api_key, disabled FROM press_user
          |WHERE api_key = ?""".stripMargin
      )
    ): st =>
      st.setString(1, apiKey)
      Using.resource(st.executeQuery()): rs =>
        Option.when(rs.next())(readAuthRow(rs))

  def isAdmin(c: Connection, userId: Long): Boolean =
    Using.resource(
      c.prepareStatement("SELECT 1 FROM user_role WHERE user_id = ? AND role = 'ADMIN'")
    ): st =>
      st.setLong(1, userId)
      Using.resource(st.executeQuery()): rs =>
        rs.next()

  def loadUserModel(c: Connection, userId: Long): Option[UserModel] =
    Using.resource(
      c.prepareStatement(
        """SELECT id, name, email, disabled, api_key, last_force_refresh, created, last_login
          |FROM press_user WHERE id = ?""".stripMargin
      )
    ): st =>
      st.setLong(1, userId)
      Using.resource(st.executeQuery()): rs =>
        if !rs.next() then None
        else
          val admin = isAdmin(c, userId)
          Some(
            UserModel(
              id = rs.getLong(1),
              name = rs.getString(2),
              email = Option(rs.getString(3)).filter(_.nonEmpty),
              enabled = !rs.getBoolean(4),
              apiKey = Option(rs.getString(5)).filter(_.nonEmpty),
              lastForceRefresh = Option(rs.getTimestamp(6)).map(tsIso),
              admin = admin,
              created = Option(rs.getTimestamp(7)).map(tsIso),
              lastLogin = Option(rs.getTimestamp(8)).map(tsIso)
            )
          )

  def updateEmail(c: Connection, userId: Long, email: Option[String]): Unit =
    Using.resource(c.prepareStatement("UPDATE press_user SET email = ? WHERE id = ?")): st =>
      email match
        case Some(e) => st.setString(1, e)
        case None => st.setNull(1, Types.VARCHAR)
      st.setLong(2, userId)
      (st.executeUpdate(): Unit)

  def updatePassword(c: Connection, userId: Long, hash: Array[Byte], salt: Array[Byte]): Unit =
    Using.resource(c.prepareStatement("UPDATE press_user SET password_hash = ?, salt = ? WHERE id = ?")): st =>
      st.setBytes(1, hash)
      st.setBytes(2, salt)
      st.setLong(3, userId)
      (st.executeUpdate(): Unit)

  def setApiKey(c: Connection, userId: Long, apiKey: Option[String]): Unit =
    Using.resource(c.prepareStatement("UPDATE press_user SET api_key = ? WHERE id = ?")): st =>
      apiKey match
        case Some(k) => st.setString(1, k)
        case None => st.setNull(1, Types.VARCHAR)
      st.setLong(2, userId)
      (st.executeUpdate(): Unit)

  def emailTakenByOther(c: Connection, email: String, exceptUserId: Long): Boolean =
    Using.resource(
      c.prepareStatement(
        "SELECT 1 FROM press_user WHERE email IS NOT NULL AND LOWER(email) = LOWER(?) AND id <> ?"
      )
    ): st =>
      st.setString(1, email)
      st.setLong(2, exceptUserId)
      Using.resource(st.executeQuery()): rs =>
        rs.next()

  private def readAuthRow(rs: java.sql.ResultSet): StoredUserAuth =
    StoredUserAuth(
      id = rs.getLong(1),
      name = rs.getString(2),
      email = Option(rs.getString(3)).filter(_.nonEmpty),
      passwordHash = rs.getBytes(4),
      salt = rs.getBytes(5),
      apiKey = Option(rs.getString(6)).filter(_.nonEmpty),
      disabled = rs.getBoolean(7)
    )

  private def tsIso(ts: Timestamp): String =
    ts.toInstant.atOffset(ZoneOffset.UTC).toString

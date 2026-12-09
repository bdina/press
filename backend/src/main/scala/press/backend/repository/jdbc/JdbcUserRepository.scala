package press.backend.repository.jdbc

import java.sql.Connection
import java.sql.Timestamp
import java.sql.Types
import java.time.ZoneOffset
import java.util.UUID
import press.backend.api.dto.UserModel
import scala.util.Using

object JdbcUserRepository:
  final case class GReaderStoredCredentials(
    id: UUID,
    name: String,
    readerPasswordHash: Array[Byte],
    readerSalt: Array[Byte],
    disabled: Boolean
  )

  final case class StoredUserAuth(
    id: UUID,
    name: String,
    email: Option[String],
    passwordHash: Array[Byte],
    salt: Array[Byte],
    apiKey: Option[String],
    disabled: Boolean,
    passwordChangeRequired: Boolean
  )

  def countUsers(c: Connection): Long =
    Using.resource(c.createStatement()): st =>
      Using.resource(st.executeQuery("SELECT COUNT(*) FROM press_user")): rs =>
        rs.next()
        rs.getLong(1)

  def insertUser(
      c: Connection,
      name: String,
      email: Option[String],
      hash: Array[Byte],
      salt: Array[Byte],
      fullName: Option[String] = None
  ): UUID =
    val id = ResourceId.newId()
    Using.resource(
      c.prepareStatement(
        """INSERT INTO press_user (id, name, email, password_hash, salt, full_name)
          |VALUES (?, ?, ?, ?, ?, ?)""".stripMargin
      )
    ): st =>
      ResourceId.setUuid(st, 1, id)
      st.setString(2, name)
      email match
        case Some(e) => st.setString(3, e)
        case None => st.setNull(3, Types.VARCHAR)
      st.setBytes(4, hash)
      st.setBytes(5, salt)
      fullName match
        case Some(fn) if fn.trim.nonEmpty => st.setString(6, fn.trim)
        case _ => st.setNull(6, Types.VARCHAR)
      val _ = st.executeUpdate()
      id

  def insertRole(c: Connection, userId: UUID, role: String): Unit =
    Using.resource(c.prepareStatement("INSERT INTO user_role (user_id, role) VALUES (?, ?)")): st =>
      ResourceId.setUuid(st, 1, userId)
      st.setString(2, role)
      (st.executeUpdate(): Unit)

  def findById(c: Connection, userId: UUID): Option[StoredUserAuth] =
    Using.resource(
      c.prepareStatement(
        """SELECT id, name, email, password_hash, salt, api_key, disabled, password_change_required
          |FROM press_user WHERE id = ?""".stripMargin
      )
    ): st =>
      ResourceId.setUuid(st, 1, userId)
      Using.resource(st.executeQuery()): rs =>
        Option.when(rs.next())(readAuthRow(rs))

  def findByName(c: Connection, name: String): Option[StoredUserAuth] =
    Using.resource(
      c.prepareStatement(
        """SELECT id, name, email, password_hash, salt, api_key, disabled, password_change_required
          |FROM press_user WHERE name = ?""".stripMargin
      )
    ): st =>
      st.setString(1, name)
      Using.resource(st.executeQuery()): rs =>
        Option.when(rs.next())(readAuthRow(rs))

  def findGReaderCredentials(c: Connection, name: String): Option[GReaderStoredCredentials] =
    Using.resource(
      c.prepareStatement(
        """SELECT id, name, reader_api_password_hash, reader_api_salt, disabled
          |FROM press_user WHERE name = ?""".stripMargin
      )
    ): st =>
      st.setString(1, name.trim)
      Using.resource(st.executeQuery()): rs =>
        if !rs.next() then None
        else
          val rh = rs.getBytes(3)
          val rsalt = rs.getBytes(4)
          if rh == null || rsalt == null || rh.length == 0 || rsalt.length == 0 then None
          else
            Some(
              GReaderStoredCredentials(
                id = ResourceId.getUuid(rs, 1),
                name = rs.getString(2),
                readerPasswordHash = rh,
                readerSalt = rsalt,
                disabled = rs.getBoolean(5)
              )
            )

  def setReaderApiPassword(c: Connection, userId: UUID, hash: Array[Byte], salt: Array[Byte]): Unit =
    Using.resource(
      c.prepareStatement(
        """UPDATE press_user SET reader_api_password_hash = ?, reader_api_salt = ? WHERE id = ?"""
      )
    ): st =>
      st.setBytes(1, hash)
      st.setBytes(2, salt)
      ResourceId.setUuid(st, 3, userId)
      (st.executeUpdate(): Unit)

  def clearReaderApiPassword(c: Connection, userId: UUID): Unit =
    Using.resource(
      c.prepareStatement(
        """UPDATE press_user SET reader_api_password_hash = NULL, reader_api_salt = NULL WHERE id = ?"""
      )
    ): st =>
      ResourceId.setUuid(st, 1, userId)
      (st.executeUpdate(): Unit)

  def findByApiKey(c: Connection, apiKey: String): Option[StoredUserAuth] =
    Using.resource(
      c.prepareStatement(
        """SELECT id, name, email, password_hash, salt, api_key, disabled, password_change_required
          |FROM press_user WHERE api_key = ?""".stripMargin
      )
    ): st =>
      st.setString(1, apiKey)
      Using.resource(st.executeQuery()): rs =>
        Option.when(rs.next())(readAuthRow(rs))

  def isAdmin(c: Connection, userId: UUID): Boolean =
    Using.resource(
      c.prepareStatement("SELECT 1 FROM user_role WHERE user_id = ? AND role = 'ADMIN'")
    ): st =>
      ResourceId.setUuid(st, 1, userId)
      Using.resource(st.executeQuery()): rs =>
        rs.next()

  def loadUserModel(c: Connection, userId: UUID): Option[UserModel] =
    Using.resource(
      c.prepareStatement(
        """SELECT id, name, full_name, email, disabled, api_key, last_force_refresh, created, last_login,
          |password_change_required,
          |(SELECT EXISTS (SELECT 1 FROM user_role r WHERE r.user_id = press_user.id AND r.role = 'ADMIN')) AS admin_flag,
          |(reader_api_password_hash IS NOT NULL) AS reader_api_configured
          |FROM press_user WHERE id = ?""".stripMargin
      )
    ): st =>
      ResourceId.setUuid(st, 1, userId)
      Using.resource(st.executeQuery()): rs =>
        if !rs.next() then None
        else
          Some(
            UserModel(
              id = ResourceId.getUuid(rs, 1).toString,
              name = rs.getString(2),
              fullName = Option(rs.getString(3)).filter(_.nonEmpty),
              email = Option(rs.getString(4)).filter(_.nonEmpty),
              enabled = !rs.getBoolean(5),
              apiKey = Option(rs.getString(6)).filter(_.nonEmpty),
              lastForceRefresh = Option(rs.getTimestamp(7)).map(tsIso),
              admin = rs.getBoolean(11),
              passwordChangeRequired = rs.getBoolean(10),
              created = Option(rs.getTimestamp(8)).map(tsIso),
              lastLogin = Option(rs.getTimestamp(9)).map(tsIso),
              readerApiPasswordConfigured = rs.getBoolean(12)
            )
          )

  def updateEmail(c: Connection, userId: UUID, email: Option[String]): Unit =
    Using.resource(c.prepareStatement("UPDATE press_user SET email = ? WHERE id = ?")): st =>
      email match
        case Some(e) => st.setString(1, e)
        case None => st.setNull(1, Types.VARCHAR)
      ResourceId.setUuid(st, 2, userId)
      (st.executeUpdate(): Unit)

  def updatePassword(c: Connection, userId: UUID, hash: Array[Byte], salt: Array[Byte]): Unit =
    Using.resource(
      c.prepareStatement(
        """UPDATE press_user SET password_hash = ?, salt = ?, password_change_required = FALSE WHERE id = ?"""
      )
    ): st =>
      st.setBytes(1, hash)
      st.setBytes(2, salt)
      ResourceId.setUuid(st, 3, userId)
      (st.executeUpdate(): Unit)

  def updateFullName(c: Connection, userId: UUID, fullName: Option[String]): Unit =
    Using.resource(c.prepareStatement("UPDATE press_user SET full_name = ? WHERE id = ?")): st =>
      fullName match
        case Some(s) if s.nonEmpty => st.setString(1, s)
        case _ => st.setNull(1, Types.VARCHAR)
      ResourceId.setUuid(st, 2, userId)
      (st.executeUpdate(): Unit)

  def setPasswordChangeRequired(c: Connection, userId: UUID, required: Boolean): Unit =
    Using.resource(
      c.prepareStatement("UPDATE press_user SET password_change_required = ? WHERE id = ?")
    ): st =>
      st.setBoolean(1, required)
      ResourceId.setUuid(st, 2, userId)
      (st.executeUpdate(): Unit)

  def setApiKey(c: Connection, userId: UUID, apiKey: Option[String]): Unit =
    Using.resource(c.prepareStatement("UPDATE press_user SET api_key = ? WHERE id = ?")): st =>
      apiKey match
        case Some(k) => st.setString(1, k)
        case None => st.setNull(1, Types.VARCHAR)
      ResourceId.setUuid(st, 2, userId)
      (st.executeUpdate(): Unit)

  def emailTakenByOther(c: Connection, email: String, exceptUserId: Option[UUID]): Boolean =
    val sql = exceptUserId match
      case Some(_) => "SELECT 1 FROM press_user WHERE email IS NOT NULL AND LOWER(email) = LOWER(?) AND id <> ?"
      case None => "SELECT 1 FROM press_user WHERE email IS NOT NULL AND LOWER(email) = LOWER(?)"
    Using.resource(c.prepareStatement(sql)): st =>
      st.setString(1, email)
      exceptUserId.foreach(ResourceId.setUuid(st, 2, _))
      Using.resource(st.executeQuery()): rs =>
        rs.next()

  def nameTakenByOther(c: Connection, name: String, exceptUserId: Option[UUID]): Boolean =
    findByName(c, name.trim).exists(u => !exceptUserId.contains(u.id))

  def countAdminUsers(c: Connection): Long =
    Using.resource(c.createStatement()): st =>
      Using.resource(st.executeQuery("SELECT COUNT(*) FROM user_role WHERE role = 'ADMIN'")): rs =>
        rs.next()
        rs.getLong(1)

  def listAllUserModels(c: Connection): List[UserModel] =
    Using.resource(c.createStatement()): st =>
      Using.resource(
        st.executeQuery(
            """SELECT u.id, u.name, u.full_name, u.email, u.disabled, u.api_key, u.last_force_refresh, u.created, u.last_login,
            |u.password_change_required,
            |EXISTS (SELECT 1 FROM user_role r WHERE r.user_id = u.id AND r.role = 'ADMIN') AS admin_flag,
            |(u.reader_api_password_hash IS NOT NULL) AS reader_api_configured
            |FROM press_user u ORDER BY u.id""".stripMargin
        )
      ): rs =>
        val b = List.newBuilder[UserModel]
        while rs.next() do
          b += UserModel(
            id = ResourceId.getUuid(rs, 1).toString,
            name = rs.getString(2),
            fullName = Option(rs.getString(3)).filter(_.nonEmpty),
            email = Option(rs.getString(4)).filter(_.nonEmpty),
            enabled = !rs.getBoolean(5),
            apiKey = Option(rs.getString(6)).filter(_.nonEmpty),
            lastForceRefresh = Option(rs.getTimestamp(7)).map(tsIso),
            admin = rs.getBoolean(11),
            passwordChangeRequired = rs.getBoolean(10),
            created = Option(rs.getTimestamp(8)).map(tsIso),
            lastLogin = Option(rs.getTimestamp(9)).map(tsIso),
            readerApiPasswordConfigured = rs.getBoolean(12)
          )
        b.result()

  def updateUserIdentity(
    c: Connection,
    userId: UUID,
    name: String,
    email: Option[String],
    disabled: Boolean
  ): Unit =
    Using.resource(
      c.prepareStatement("UPDATE press_user SET name = ?, email = ?, disabled = ? WHERE id = ?")
    ): st =>
      st.setString(1, name)
      email match
        case Some(e) => st.setString(2, e)
        case None => st.setNull(2, Types.VARCHAR)
      st.setBoolean(3, disabled)
      ResourceId.setUuid(st, 4, userId)
      (st.executeUpdate(): Unit)

  def setUserAdmin(c: Connection, userId: UUID, admin: Boolean): Unit =
    if admin then
      if !isAdmin(c, userId) then insertRole(c, userId, "ADMIN")
    else
      Using.resource(
        c.prepareStatement("DELETE FROM user_role WHERE user_id = ? AND role = 'ADMIN'")
      ): st =>
        ResourceId.setUuid(st, 1, userId)
        (st.executeUpdate(): Unit)

  def deletePressUser(c: Connection, userId: UUID): Boolean =
    Using.resource(c.prepareStatement("DELETE FROM press_user WHERE id = ?")): st =>
      ResourceId.setUuid(st, 1, userId)
      st.executeUpdate() > 0

  def adminMetricCounts(c: Connection): (Long, Long) =
    val userCount =
      Using.resource(c.createStatement()): st =>
        Using.resource(st.executeQuery("SELECT COUNT(*) FROM press_user")): rs =>
          rs.next()
          rs.getLong(1)
    val feedCount =
      Using.resource(c.createStatement()): st =>
        Using.resource(st.executeQuery("SELECT COUNT(*) FROM feed")): rs =>
          rs.next()
          rs.getLong(1)
    (userCount, feedCount)

  private def readAuthRow(rs: java.sql.ResultSet): StoredUserAuth =
    StoredUserAuth(
      id = ResourceId.getUuid(rs, 1),
      name = rs.getString(2),
      email = Option(rs.getString(3)).filter(_.nonEmpty),
      passwordHash = rs.getBytes(4),
      salt = rs.getBytes(5),
      apiKey = Option(rs.getString(6)).filter(_.nonEmpty),
      disabled = rs.getBoolean(7),
      passwordChangeRequired = rs.getBoolean(8)
    )

  private def tsIso(ts: Timestamp): String =
    ts.toInstant.atOffset(ZoneOffset.UTC).toString

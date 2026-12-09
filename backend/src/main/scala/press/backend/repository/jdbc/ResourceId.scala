package press.backend.repository.jdbc

import java.security.SecureRandom
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types
import java.util.UUID

object ResourceId:
  private val CanonicalUuid =
    """^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$""".r

  private val random = new SecureRandom()
  private val stateLock = new Object
  private var lastMs: Long = -1L
  private var seq: Int = 0

  def newId(): UUID = newUuidV7(System.currentTimeMillis())

  private[backend] def newUuidV7(nowMs: Long): UUID =
    val (tsMs, seq12) = stateLock.synchronized:
      if nowMs > lastMs then
        lastMs = nowMs
        seq = random.nextInt(1 << 11)
      else
        seq += 1
        if seq >= (1 << 12) then
          lastMs += 1L
          seq = 0
      (lastMs, seq)
    val msb =
      ((tsMs & 0xFFFFFFFFFFFFL) << 16) |
        (0x7L << 12) |
        (seq12.toLong & 0xFFFL)
    val lsb =
      (random.nextLong() & 0x3FFFFFFFFFFFFFFFL) |
        0x8000000000000000L
    new UUID(msb, lsb)

  def parse(raw: String): Option[UUID] =
    val t = raw.trim
    if CanonicalUuid.matches(t) then
      try Some(UUID.fromString(t))
      catch case _: IllegalArgumentException => None
    else None

  def getUuid(rs: ResultSet, idx: Int): UUID =
    UUID.fromString(rs.getString(idx))

  def getOptUuid(rs: ResultSet, idx: Int): Option[UUID] =
    Option(rs.getString(idx)).map(UUID.fromString)

  def setUuid(st: PreparedStatement, idx: Int, id: UUID): Unit =
    st.setString(idx, id.toString)

  def setOptUuid(st: PreparedStatement, idx: Int, id: Option[UUID]): Unit =
    id match
      case Some(u) => st.setString(idx, u.toString)
      case None => st.setNull(idx, Types.VARCHAR)

package press.backend.repository.jdbc

import java.sql.Connection
import java.sql.Statement
import java.sql.Types
import scala.util.Using

object JdbcFeedCategoryRepository:
  final case class CategoryRow(
    id: Long,
    userId: Long,
    parentId: Option[Long],
    name: String,
    position: Int,
    collapsed: Boolean
  )

  private def readParentId(rs: java.sql.ResultSet, idx: Int): Option[Long] =
    val v = rs.getLong(idx)
    if rs.wasNull() then None else Some(v)

  def listByUser(c: Connection, userId: Long): List[CategoryRow] =
    Using.resource(
      c.prepareStatement(
        """SELECT id, user_id, parent_id, name, position, collapsed
          |FROM feed_category WHERE user_id = ? ORDER BY parent_id NULLS FIRST, position, id""".stripMargin
      )
    ): st =>
      st.setLong(1, userId)
      Using.resource(st.executeQuery()): rs =>
        val b = List.newBuilder[CategoryRow]
        while rs.next() do
          b += CategoryRow(
            id = rs.getLong(1),
            userId = rs.getLong(2),
            parentId = readParentId(rs, 3),
            name = rs.getString(4),
            position = rs.getInt(5),
            collapsed = rs.getBoolean(6)
          )
        b.result()

  def findByUserAndName(c: Connection, userId: Long, name: String): Option[CategoryRow] =
    Using.resource(
      c.prepareStatement(
        """SELECT id, user_id, parent_id, name, position, collapsed
          |FROM feed_category WHERE user_id = ? AND name = ? ORDER BY id""".stripMargin
      )
    ): st =>
      st.setLong(1, userId)
      st.setString(2, name)
      Using.resource(st.executeQuery()): rs =>
       if !rs.next() then None
       else
          Some(
            CategoryRow(
              rs.getLong(1),
              rs.getLong(2),
              readParentId(rs, 3),
              rs.getString(4),
              rs.getInt(5),
              rs.getBoolean(6)
            )
          )

  def findByIdForUser(c: Connection, userId: Long, categoryId: Long): Option[CategoryRow] =
    Using.resource(
      c.prepareStatement(
        """SELECT id, user_id, parent_id, name, position, collapsed
          |FROM feed_category WHERE id = ? AND user_id = ?""".stripMargin
      )
    ): st =>
      st.setLong(1, categoryId)
      st.setLong(2, userId)
      Using.resource(st.executeQuery()): rs =>
        Option.when(rs.next())(
          CategoryRow(
            rs.getLong(1),
            rs.getLong(2),
            readParentId(rs, 3),
            rs.getString(4),
            rs.getInt(5),
            rs.getBoolean(6)
          )
        )

  def insert(c: Connection, userId: Long, name: String, parentId: Option[Long]): Long =
    val nextPos = nextPosition(c, userId, parentId)
    Using.resource(
      c.prepareStatement(
        """INSERT INTO feed_category (user_id, parent_id, name, position)
          |VALUES (?, ?, ?, ?)""".stripMargin,
        Statement.RETURN_GENERATED_KEYS
      )
    ): st =>
      st.setLong(1, userId)
      parentId match
        case Some(p) => st.setLong(2, p)
        case None => st.setNull(2, Types.BIGINT)
      st.setString(3, name)
      st.setInt(4, nextPos)
      st.executeUpdate()
      Using.resource(st.getGeneratedKeys): keys =>
        keys.next()
        keys.getLong(1)

  def delete(c: Connection, userId: Long, categoryId: Long): Boolean =
    Using.resource(
      c.prepareStatement("DELETE FROM feed_category WHERE id = ? AND user_id = ?")
    ): st =>
      st.setLong(1, categoryId)
      st.setLong(2, userId)
      st.executeUpdate() > 0

  def update(
      c: Connection,
      userId: Long,
      categoryId: Long,
      name: Option[String],
      parentId: Option[Option[Long]],
      position: Option[Int]
  ): Boolean =
    findByIdForUser(c, userId, categoryId) match
      case None => false
      case Some(row) =>
        val newName = name.getOrElse(row.name)
        val newParent = parentId match
          case Some(p) => p
          case None => row.parentId
        val newPos = position.getOrElse(row.position)
        Using.resource(
          c.prepareStatement(
            """UPDATE feed_category SET name = ?, parent_id = ?, position = ?
              |WHERE id = ? AND user_id = ?""".stripMargin
          )
        ): st =>
          st.setString(1, newName)
          newParent match
            case Some(p) => st.setLong(2, p)
            case None => st.setNull(2, Types.BIGINT)
          st.setInt(3, newPos)
          st.setLong(4, categoryId)
          st.setLong(5, userId)
          st.executeUpdate() > 0

  def setCollapsed(c: Connection, userId: Long, categoryId: Long, collapsed: Boolean): Boolean =
    Using.resource(
      c.prepareStatement(
        """UPDATE feed_category SET collapsed = ? WHERE id = ? AND user_id = ?""".stripMargin
      )
    ): st =>
      st.setBoolean(1, collapsed)
      st.setLong(2, categoryId)
      st.setLong(3, userId)
      st.executeUpdate() > 0

  def subtreeIdsInMemory(cats: List[CategoryRow], rootCategoryId: Long): Set[Long] =
    if !cats.exists(_.id == rootCategoryId) then Set.empty
    else
      val childrenByParent = cats.groupBy(_.parentId)
      val visited = scala.collection.mutable.HashSet[Long](rootCategoryId)
      val queue = scala.collection.mutable.ArrayDeque[Long](rootCategoryId)
      while queue.nonEmpty do
        val cur = queue.removeHead()
        childrenByParent.get(Some(cur)).foreach: kids =>
          kids.foreach: k =>
            if visited.add(k.id) then queue.append(k.id)
      visited.toSet

  def categorySubtreeIds(c: Connection, userId: Long, rootCategoryId: Long): List[Long] =
    Using.resource(
      c.prepareStatement(
        """WITH RECURSIVE sub(id) AS (
          |  SELECT id FROM feed_category WHERE id = ? AND user_id = ?
          |  UNION ALL
          |  SELECT c.id FROM feed_category c
          |  INNER JOIN sub s ON c.parent_id = s.id
          |  WHERE c.user_id = ?
          |)
          |SELECT id FROM sub""".stripMargin
      )
    ): st =>
      st.setLong(1, rootCategoryId)
      st.setLong(2, userId)
      st.setLong(3, userId)
      Using.resource(st.executeQuery()): rs =>
        val b = List.newBuilder[Long]
        while rs.next() do b += rs.getLong(1)
        b.result()

  def isDescendantOf(c: Connection, userId: Long, ancestorId: Long, nodeId: Long): Boolean =
    var pidOpt = findByIdForUser(c, userId, nodeId).flatMap(_.parentId)
    var guard = 0
    while pidOpt.isDefined && guard < 1000 do
      guard += 1
      if pidOpt.get == ancestorId then return true
      pidOpt = findByIdForUser(c, userId, pidOpt.get).flatMap(_.parentId)
    false

  private def nextPosition(c: Connection, userId: Long, parentId: Option[Long]): Int =
    val sql = parentId match
      case Some(_) =>
        """SELECT COALESCE(MAX(position), -1) + 1 FROM feed_category
          |WHERE user_id = ? AND parent_id = ?""".stripMargin
      case None =>
        """SELECT COALESCE(MAX(position), -1) + 1 FROM feed_category
          |WHERE user_id = ? AND parent_id IS NULL""".stripMargin
    Using.resource(c.prepareStatement(sql)): st =>
      st.setLong(1, userId)
      parentId.foreach(st.setLong(2, _))
      Using.resource(st.executeQuery()): rs =>
        rs.next()
        rs.getInt(1)

package press.backend.repository.jdbc

import java.sql.Connection
import java.util.UUID
import scala.util.Using

object JdbcFeedCategoryRepository:
  final case class CategoryRow(
    id: UUID,
    userId: UUID,
    parentId: Option[UUID],
    name: String,
    position: Int,
    collapsed: Boolean
  )

  private def readCategoryRow(rs: java.sql.ResultSet): CategoryRow =
    CategoryRow(
      id = ResourceId.getUuid(rs, 1),
      userId = ResourceId.getUuid(rs, 2),
      parentId = ResourceId.getOptUuid(rs, 3),
      name = rs.getString(4),
      position = rs.getInt(5),
      collapsed = rs.getBoolean(6)
    )

  def listByUser(c: Connection, userId: UUID): List[CategoryRow] =
    Using.resource(
      c.prepareStatement(
        """SELECT id, user_id, parent_id, name, position, collapsed
          |FROM feed_category WHERE user_id = ? ORDER BY parent_id NULLS FIRST, position, id""".stripMargin
      )
    ): st =>
      ResourceId.setUuid(st, 1, userId)
      Using.resource(st.executeQuery()): rs =>
        val b = List.newBuilder[CategoryRow]
        while rs.next() do b += readCategoryRow(rs)
        b.result()

  def findByUserAndName(c: Connection, userId: UUID, name: String): Option[CategoryRow] =
    Using.resource(
      c.prepareStatement(
        """SELECT id, user_id, parent_id, name, position, collapsed
          |FROM feed_category WHERE user_id = ? AND name = ? ORDER BY id""".stripMargin
      )
    ): st =>
      ResourceId.setUuid(st, 1, userId)
      st.setString(2, name)
      Using.resource(st.executeQuery()): rs =>
        Option.when(rs.next())(readCategoryRow(rs))

  def findByIdForUser(c: Connection, userId: UUID, categoryId: UUID): Option[CategoryRow] =
    Using.resource(
      c.prepareStatement(
        """SELECT id, user_id, parent_id, name, position, collapsed
          |FROM feed_category WHERE id = ? AND user_id = ?""".stripMargin
      )
    ): st =>
      ResourceId.setUuid(st, 1, categoryId)
      ResourceId.setUuid(st, 2, userId)
      Using.resource(st.executeQuery()): rs =>
        Option.when(rs.next())(readCategoryRow(rs))

  def insert(c: Connection, userId: UUID, name: String, parentId: Option[UUID]): UUID =
    val id = ResourceId.newId()
    val nextPos = nextPosition(c, userId, parentId)
    Using.resource(
      c.prepareStatement(
        """INSERT INTO feed_category (id, user_id, parent_id, name, position)
          |VALUES (?, ?, ?, ?, ?)""".stripMargin
      )
    ): st =>
      ResourceId.setUuid(st, 1, id)
      ResourceId.setUuid(st, 2, userId)
      ResourceId.setOptUuid(st, 3, parentId)
      st.setString(4, name)
      st.setInt(5, nextPos)
      val _ = st.executeUpdate()
      id

  def delete(c: Connection, userId: UUID, categoryId: UUID): Boolean =
    Using.resource(
      c.prepareStatement("DELETE FROM feed_category WHERE id = ? AND user_id = ?")
    ): st =>
      ResourceId.setUuid(st, 1, categoryId)
      ResourceId.setUuid(st, 2, userId)
      st.executeUpdate() > 0

  def update(
      c: Connection,
      userId: UUID,
      categoryId: UUID,
      name: Option[String],
      parentId: Option[Option[UUID]],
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
          ResourceId.setOptUuid(st, 2, newParent)
          st.setInt(3, newPos)
          ResourceId.setUuid(st, 4, categoryId)
          ResourceId.setUuid(st, 5, userId)
          st.executeUpdate() > 0

  def setCollapsed(c: Connection, userId: UUID, categoryId: UUID, collapsed: Boolean): Boolean =
    Using.resource(
      c.prepareStatement(
        """UPDATE feed_category SET collapsed = ? WHERE id = ? AND user_id = ?""".stripMargin
      )
    ): st =>
      st.setBoolean(1, collapsed)
      ResourceId.setUuid(st, 2, categoryId)
      ResourceId.setUuid(st, 3, userId)
      st.executeUpdate() > 0

  def subtreeIdsInMemory(cats: List[CategoryRow], rootCategoryId: UUID): Set[UUID] =
    if !cats.exists(_.id == rootCategoryId) then Set.empty
    else
      val childrenByParent = cats.groupBy(_.parentId)
      val visited = scala.collection.mutable.HashSet[UUID](rootCategoryId)
      val queue = scala.collection.mutable.ArrayDeque[UUID](rootCategoryId)
      while queue.nonEmpty do
        val cur = queue.removeHead()
        childrenByParent.get(Some(cur)).foreach: kids =>
          kids.foreach: k =>
            if visited.add(k.id) then queue.append(k.id)
      visited.toSet

  def categorySubtreeIds(c: Connection, userId: UUID, rootCategoryId: UUID): List[UUID] =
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
      ResourceId.setUuid(st, 1, rootCategoryId)
      ResourceId.setUuid(st, 2, userId)
      ResourceId.setUuid(st, 3, userId)
      Using.resource(st.executeQuery()): rs =>
        val b = List.newBuilder[UUID]
        while rs.next() do b += ResourceId.getUuid(rs, 1)
        b.result()

  def isDescendantOf(c: Connection, userId: UUID, ancestorId: UUID, nodeId: UUID): Boolean =
    var pidOpt = findByIdForUser(c, userId, nodeId).flatMap(_.parentId)
    var guard = 0
    while pidOpt.isDefined && guard < 1000 do
      guard += 1
      if pidOpt.get == ancestorId then return true
      pidOpt = findByIdForUser(c, userId, pidOpt.get).flatMap(_.parentId)
    false

  private def nextPosition(c: Connection, userId: UUID, parentId: Option[UUID]): Int =
    val sql = parentId match
      case Some(_) =>
        """SELECT COALESCE(MAX(position), -1) + 1 FROM feed_category
          |WHERE user_id = ? AND parent_id = ?""".stripMargin
      case None =>
        """SELECT COALESCE(MAX(position), -1) + 1 FROM feed_category
          |WHERE user_id = ? AND parent_id IS NULL""".stripMargin
    Using.resource(c.prepareStatement(sql)): st =>
      ResourceId.setUuid(st, 1, userId)
      parentId.foreach(ResourceId.setUuid(st, 2, _))
      Using.resource(st.executeQuery()): rs =>
        rs.next()
        rs.getInt(1)

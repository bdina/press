package press.backend.repository.jdbc

import java.sql.Connection
import java.sql.Types
import java.util.UUID
import press.backend.api.dto.Settings
import scala.util.Using

object JdbcUserSettingsRepository:
  def insertDefaults(c: Connection, userId: UUID): Unit =
    Using.resource(
      c.prepareStatement(
        """INSERT INTO user_settings (user_id, reading_mode, reading_order, show_read, scroll_marks)
          |VALUES (?, 'UNREAD', 'DESC', TRUE, TRUE)""".stripMargin
      )
    ): st =>
      ResourceId.setUuid(st, 1, userId)
      (st.executeUpdate(): Unit)

  def load(c: Connection, userId: UUID): Option[Settings] =
    Using.resource(
      c.prepareStatement(
        """SELECT reading_mode, reading_order, show_read, preview_auto_read_delay_seconds,
          |preview_max_chars, preview_include_images, scroll_marks, scroll_speed, scroll_mode, language,
          |custom_css, custom_js, primary_color, tree_root_label FROM user_settings""".stripMargin + " WHERE user_id = ?"
      )
    ): st =>
      ResourceId.setUuid(st, 1, userId)
      Using.resource(st.executeQuery()): rs =>
        Option.when(rs.next()):
          val scrollSpeed =
            Option(rs.getObject(8)) match
              case Some(n: Number) => Some(n.intValue())
              case _ => None
          Settings(
            readingMode = rs.getString(1),
            readingOrder = rs.getString(2),
            showRead = rs.getBoolean(3),
            previewAutoReadDelaySeconds = rs.getInt(4),
            previewMaxChars = rs.getInt(5),
            previewIncludeImages = rs.getBoolean(6),
            sharingSettings = press.backend.api.dto.SharingSettings.default,
            scrollMarks = rs.getBoolean(7),
            customCss = Option(rs.getString(11)).filter(_.nonEmpty),
            customJs = Option(rs.getString(12)).filter(_.nonEmpty),
            language = Option(rs.getString(10)).filter(_.nonEmpty),
            scrollSpeed = scrollSpeed,
            scrollMode = Option(rs.getString(9)).filter(_.nonEmpty),
            entriesToKeepOnTopWhenScrolling = None,
            starIconDisplayMode = None,
            externalLinkIconDisplayMode = None,
            markAllAsReadConfirmation = false,
            markAllAsReadNavigateToNextUnread = false,
            customContextMenu = false,
            mobileFooter = false,
            unreadCountTitle = false,
            unreadCountFavicon = false,
            disablePullToRefresh = false,
            primaryColor = Option(rs.getString(13)).filter(_.nonEmpty),
            treeRootLabel = Option(rs.getString(14)).filter(s => s != null && s.nonEmpty)
          )

  def save(c: Connection, s: Settings, userId: UUID): Unit =
    Using.resource(
      c.prepareStatement(
        """UPDATE user_settings SET reading_mode = ?, reading_order = ?, show_read = ?,
          |preview_auto_read_delay_seconds = ?, preview_max_chars = ?, preview_include_images = ?,
          |scroll_marks = ?, scroll_speed = ?, scroll_mode = ?, language = ?, custom_css = ?, custom_js = ?, primary_color = ?,
          |tree_root_label = ?
          |WHERE user_id = ?""".stripMargin
      )
    ): st =>
      st.setString(1, s.readingMode)
      st.setString(2, s.readingOrder)
      st.setBoolean(3, s.showRead)
      st.setInt(4, s.previewAutoReadDelaySeconds)
      st.setInt(5, s.previewMaxChars)
      st.setBoolean(6, s.previewIncludeImages)
      st.setBoolean(7, s.scrollMarks)
      s.scrollSpeed match
        case Some(v) => st.setInt(8, v)
        case None => st.setNull(8, Types.INTEGER)
      s.scrollMode match
        case Some(v) => st.setString(9, v)
        case None => st.setNull(9, Types.VARCHAR)
      s.language match
        case Some(v) => st.setString(10, v)
        case None => st.setNull(10, Types.VARCHAR)
      s.customCss match
        case Some(v) => st.setString(11, v)
        case None => st.setNull(11, Types.CLOB)
      s.customJs match
        case Some(v) => st.setString(12, v)
        case None => st.setNull(12, Types.CLOB)
      s.primaryColor match
        case Some(v) => st.setString(13, v)
        case None => st.setNull(13, Types.VARCHAR)
      s.treeRootLabel match
        case Some(v) if v.trim.nonEmpty => st.setString(14, v.trim)
        case _ => st.setNull(14, Types.VARCHAR)
      ResourceId.setUuid(st, 15, userId)
      (st.executeUpdate(): Unit)

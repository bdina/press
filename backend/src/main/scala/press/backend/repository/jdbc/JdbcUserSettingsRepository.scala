package press.backend.repository.jdbc

import java.sql.Connection
import java.sql.Types
import press.backend.api.dto.Settings
import scala.util.Using

object JdbcUserSettingsRepository:
  def insertDefaults(c: Connection, userId: Long): Unit =
    Using.resource(
      c.prepareStatement(
        """INSERT INTO user_settings (user_id, reading_mode, reading_order, show_read, scroll_marks)
          |VALUES (?, 'ALL', 'DESC', TRUE, TRUE)""".stripMargin
      )
    ): st =>
      st.setLong(1, userId)
      (st.executeUpdate(): Unit)

  def load(c: Connection, userId: Long): Option[Settings] =
    Using.resource(
      c.prepareStatement(
        """SELECT reading_mode, reading_order, show_read, scroll_marks, scroll_speed, scroll_mode, language,
          |custom_css, custom_js, primary_color FROM user_settings""".stripMargin + " WHERE user_id = ?"
      )
    ): st =>
      st.setLong(1, userId)
      Using.resource(st.executeQuery()): rs =>
        Option.when(rs.next()):
          val scrollSpeed =
            Option(rs.getObject(5)) match
              case Some(n: Number) => Some(n.intValue())
              case _ => None
          Settings(
            readingMode = rs.getString(1),
            readingOrder = rs.getString(2),
            showRead = rs.getBoolean(3),
            sharingSettings = press.backend.api.dto.SharingSettings.default,
            scrollMarks = rs.getBoolean(4),
            customCss = Option(rs.getString(8)).filter(_.nonEmpty),
            customJs = Option(rs.getString(9)).filter(_.nonEmpty),
            language = Option(rs.getString(7)).filter(_.nonEmpty),
            scrollSpeed = scrollSpeed,
            scrollMode = Option(rs.getString(6)).filter(_.nonEmpty),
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
            primaryColor = Option(rs.getString(10)).filter(_.nonEmpty)
          )

  def save(c: Connection, s: Settings, userId: Long): Unit =
    Using.resource(
      c.prepareStatement(
        """UPDATE user_settings SET reading_mode = ?, reading_order = ?, show_read = ?, scroll_marks = ?,
          |scroll_speed = ?, scroll_mode = ?, language = ?, custom_css = ?, custom_js = ?, primary_color = ?
          |WHERE user_id = ?""".stripMargin
      )
    ): st =>
      st.setString(1, s.readingMode)
      st.setString(2, s.readingOrder)
      st.setBoolean(3, s.showRead)
      st.setBoolean(4, s.scrollMarks)
      s.scrollSpeed match
        case Some(v) => st.setInt(5, v)
        case None => st.setNull(5, Types.INTEGER)
      s.scrollMode match
        case Some(v) => st.setString(6, v)
        case None => st.setNull(6, Types.VARCHAR)
      s.language match
        case Some(v) => st.setString(7, v)
        case None => st.setNull(7, Types.VARCHAR)
      s.customCss match
        case Some(v) => st.setString(8, v)
        case None => st.setNull(8, Types.CLOB)
      s.customJs match
        case Some(v) => st.setString(9, v)
        case None => st.setNull(9, Types.CLOB)
      s.primaryColor match
        case Some(v) => st.setString(10, v)
        case None => st.setNull(10, Types.VARCHAR)
      st.setLong(11, userId)
      (st.executeUpdate(): Unit)

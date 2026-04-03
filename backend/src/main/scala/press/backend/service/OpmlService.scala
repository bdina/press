package press.backend.service

import press.backend.api.AuthUser
import press.backend.api.dto.ApiError
import press.backend.api.dto.SubscribeRequest
import press.backend.repository.jdbc.JdbcFeedSubscriptionRepository

import java.nio.charset.StandardCharsets
import javax.sql.DataSource
import scala.util.Using
import scala.xml.XML

object OpmlService:
  def exportOpml(ds: DataSource, auth: AuthUser): String =
    val subs =
      Using.resource(ds.getConnection)(c => JdbcFeedSubscriptionRepository.listByUser(c, auth.userId))
    val outlines =
      subs.flatMap: s =>
        val u = s.rssUrl.trim
        if u.isEmpty then None
        else
          val t0 = s.title.trim
          val t = if t0.nonEmpty then t0 else u
          Some(
            s"""    <outline text="${xmlAttr(t)}" title="${xmlAttr(t)}" xmlUrl="${xmlAttr(u)}" type="rss" />"""
          )
    s"""<?xml version="1.0" encoding="UTF-8"?>
       |<opml version="1.0">
       |  <head><title>PRESS subscriptions</title></head>
       |  <body>
       |${outlines.mkString("\n")}
       |  </body>
       |</opml>
       |""".stripMargin

  def importOpml(ds: DataSource, auth: AuthUser, bytes: Array[Byte]): Either[ApiError, Unit] =
    val text =
      try String(bytes, StandardCharsets.UTF_8)
      catch
        case _: Exception => return Left(ApiError("invalid OPML encoding", Some("BAD_REQUEST")))
    val doc =
      try XML.loadString(text)
      catch
        case _: Exception => return Left(ApiError("invalid OPML", Some("PARSE_FAILED")))
    val pairs = (doc \\ "outline").flatMap(collectOutlines).toList
    pairs.foreach: (title, url) =>
      val t = title.trim
      val u = url.trim
      if u.nonEmpty then
        val req = SubscribeRequest(title = if t.nonEmpty then t else u, url = u, categoryId = None)
        val _ = FeedService.subscribe(ds, auth, req)
        ()
    Right(())

  private def collectOutlines(n: scala.xml.Node): List[(String, String)] =
    val label =
      Option((n \ "@text").text).map(_.trim).filter(_.nonEmpty)
        .orElse(Option((n \ "@title").text).map(_.trim).filter(_.nonEmpty))
        .getOrElse("")
    Option((n \ "@xmlUrl").text).map(_.trim).filter(_.nonEmpty).toList.map(u => (label, u))

  private def xmlAttr(s: String): String =
    s.flatMap:
      case '&' => "&amp;"
      case '"' => "&quot;"
      case '<' => "&lt;"
      case '>' => "&gt;"
      case c => c.toString

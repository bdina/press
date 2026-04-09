package press.backend.api

import org.apache.pekko.http.scaladsl.model.ContentTypes
import org.apache.pekko.http.scaladsl.model.HttpEntity
import org.apache.pekko.http.scaladsl.model.StatusCodes
import org.apache.pekko.http.scaladsl.server.AuthenticationFailedRejection
import org.apache.pekko.http.scaladsl.server.AuthenticationFailedRejection.CredentialsMissing
import org.apache.pekko.http.scaladsl.server.AuthenticationFailedRejection.CredentialsRejected
import org.apache.pekko.http.scaladsl.server.Directive1
import org.apache.pekko.http.scaladsl.server.Directives.*
import org.apache.pekko.http.scaladsl.server.Route
import org.apache.pekko.http.scaladsl.model.headers.HttpChallenges
import press.backend.greader.GReaderService
import press.backend.greader.GReaderSessionStore
import javax.sql.DataSource
import org.slf4j.LoggerFactory
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.blocking

object GReaderRoutes:
  private val log = LoggerFactory.getLogger(getClass.getName.stripSuffix("$"))

  private def googleAuthKey(headerValue: String): String =
    val t = headerValue.trim
    val low = t.toLowerCase
    val p = "googlelogin auth="
    if low.startsWith(p) then t.substring(p.length).trim
    else t

  private def parseUrlEncoded(body: String): List[(String, String)] =
    body.trim match
      case "" => Nil
      case raw =>
        raw.split('&').toList.flatMap: segment =>
          segment.split("=", 2) match
            case Array(k) =>
              val dk = urlDec(k)
              List(dk -> "")
            case Array(k, v) =>
              List(urlDec(k) -> urlDec(v))
            case _ => Nil

  private def urlDec(s: String): String =
    try java.net.URLDecoder.decode(s, java.nio.charset.StandardCharsets.UTF_8)
    catch
      case _: Exception => s

  private def foldFormMap(pairs: List[(String, String)]): Map[String, String] =
    pairs.foldLeft(Map.empty[String, String])((acc, kv) => acc.updated(kv._1, kv._2))

  private def itemIs(pairs: List[(String, String)]): List[String] =
    pairs.collect { case ("i", v) => v }

  private def withGReaderUser(sessions: GReaderSessionStore): Directive1[(Long, String)] =
    (extractRequest & optionalHeaderValueByName("Authorization")).tflatMap: (req, optHeader) =>
      optHeader match
        case None =>
          log.warn("greaderAuthFailure reason={}", "missing_authorization")
          reject(AuthenticationFailedRejection(CredentialsMissing, HttpChallenges.basic("greader")))
        case Some(h) =>
          val key = googleAuthKey(h)
          sessions.userIdForAuth(key) match
            case None =>
              log.info("greaderAuthFailure reason={} path={}", "session_not_found", req.uri.path.toString)
              reject(AuthenticationFailedRejection(CredentialsRejected, HttpChallenges.basic("greader")))
            case Some((uid, authKey)) => provide((uid, authKey))

  def build(ds: DataSource, sessions: GReaderSessionStore)(using ExecutionContext): Route =
    pathPrefix("api"):
      pathPrefix("greader.php"):
        concat(
          path("accounts" / "ClientLogin"):
            concat(
              get:
                parameters("Email".?, "Passwd".?): (em, pw) =>
                  val body =
                    blocking(GReaderService.clientLogin(ds, sessions, em.getOrElse(""), pw.getOrElse("")))
                  complete(
                    HttpEntity(ContentTypes.`text/plain(UTF-8)`, body)
                  ),
              post:
                entity(as[String]): raw =>
                  val m = foldFormMap(parseUrlEncoded(raw))
                  val body =
                    blocking:
                      GReaderService.clientLogin(
                        ds,
                        sessions,
                        m.getOrElse("Email", ""),
                        m.getOrElse("Passwd", "")
                      )
                  complete(HttpEntity(ContentTypes.`text/plain(UTF-8)`, body))
            ),
          withGReaderUser(sessions): (userId, authKey) =>
            concat(
              path("reader" / "api" / "0" / "token"):
                get:
                  onSuccess(
                    Future:
                      blocking:
                        sessions.mintActionToken(authKey) match
                          case None => Left(())
                          case Some(t) => Right(t)
                  ):
                    case Left(_) =>
                      complete(
                        StatusCodes.Unauthorized,
                        HttpEntity(ContentTypes.`text/plain(UTF-8)`, "Unauthorized")
                      )
                    case Right(t) =>
                      complete(HttpEntity(ContentTypes.`text/plain(UTF-8)`, t + "\n")),
              path("reader" / "api" / "0" / "tag" / "list"):
                get:
                  parameters("output".?): _ =>
                    val json = blocking(GReaderService.tagListJson(ds, userId))
                    complete(HttpEntity(ContentTypes.`application/json`, json)),
              path("reader" / "api" / "0" / "subscription" / "list"):
                get:
                  parameters("output".?): _ =>
                    val json = blocking(GReaderService.subscriptionListJson(ds, userId))
                    complete(HttpEntity(ContentTypes.`application/json`, json)),
              path("reader" / "api" / "0" / "unread-count"):
                get:
                  parameters("output".?, "all".?): (_, allP) =>
                    val json = blocking(GReaderService.unreadCountJson(ds, userId, allP))
                    complete(HttpEntity(ContentTypes.`application/json`, json)),
              path("reader" / "api" / "0" / "stream" / "items" / "ids"):
                get:
                  parameters(
                    "output".?,
                    "n".as[Int].?(1000),
                    "s",
                    "xt".?,
                    "ot".as[Long].?,
                    "c".?
                  ): (_, n, s, xt, ot, cont) =>
                    val json =
                      blocking(GReaderService.streamItemsIdsJson(ds, userId, s, xt, ot, n, cont))
                    complete(HttpEntity(ContentTypes.`application/json`, json)),
              path("reader" / "api" / "0" / "stream" / "items" / "contents"):
                post:
                  entity(as[String]): raw =>
                    val pairs = parseUrlEncoded(raw)
                    val m = foldFormMap(pairs)
                    val t = m.getOrElse("T", "")
                    onSuccess(Future(blocking(sessions.validActionToken(authKey, t)))):
                      case false =>
                        complete(
                          StatusCodes.Unauthorized,
                          HttpEntity(ContentTypes.`text/plain(UTF-8)`, "Unauthorized")
                        )
                      case true =>
                        val json =
                          blocking(GReaderService.streamItemsContentsJson(ds, userId, itemIs(pairs)))
                        complete(HttpEntity(ContentTypes.`application/json`, json)),
              path("reader" / "api" / "0" / "edit-tag"):
                post:
                  entity(as[String]): raw =>
                    val pairs = parseUrlEncoded(raw)
                    val m = foldFormMap(pairs)
                    val t = m.getOrElse("T", "")
                    onSuccess(Future(blocking(sessions.validActionToken(authKey, t)))):
                      case false =>
                        complete(
                          StatusCodes.Unauthorized,
                          HttpEntity(ContentTypes.`text/plain(UTF-8)`, "Unauthorized")
                        )
                      case true =>
                        val ok = blocking(GReaderService.editTag(ds, userId, itemIs(pairs), m))
                        if ok then complete(StatusCodes.OK) else complete(StatusCodes.BadRequest),
              path("reader" / "api" / "0" / "subscription" / "quickadd"):
                post:
                  entity(as[String]): raw =>
                    val pairs = parseUrlEncoded(raw)
                    val m = foldFormMap(pairs)
                    val t = m.getOrElse("T", "")
                    onSuccess(Future(blocking(sessions.validActionToken(authKey, t)))):
                      case false =>
                        complete(
                          StatusCodes.Unauthorized,
                          HttpEntity(ContentTypes.`text/plain(UTF-8)`, "Unauthorized")
                        )
                      case true =>
                        val quick = m.getOrElse("quickadd", "")
                        val json = blocking(GReaderService.quickAdd(ds, userId, quick))
                        complete(HttpEntity(ContentTypes.`application/json`, json)),
              path("reader" / "api" / "0" / "subscription" / "edit"):
                post:
                  entity(as[String]): raw =>
                    val pairs = parseUrlEncoded(raw)
                    val m = foldFormMap(pairs)
                    val t = m.getOrElse("T", "")
                    onSuccess(Future(blocking(sessions.validActionToken(authKey, t)))):
                      case false =>
                        complete(
                          StatusCodes.Unauthorized,
                          HttpEntity(ContentTypes.`text/plain(UTF-8)`, "Unauthorized")
                        )
                      case true =>
                        val ok = blocking(GReaderService.subscriptionEdit(ds, userId, m))
                        if ok then complete(StatusCodes.OK) else complete(StatusCodes.BadRequest),
              path("reader" / "api" / "0" / "subscription" / "import"):
                post:
                  entity(as[Array[Byte]]): bytes =>
                    val ok = blocking(GReaderService.importOpml(ds, userId, bytes))
                    if ok then complete(StatusCodes.OK) else complete(StatusCodes.BadRequest),
              path("reader" / "api" / "0" / "rename-tag"):
                post:
                  entity(as[String]): raw =>
                    val m = foldFormMap(parseUrlEncoded(raw))
                    val t = m.getOrElse("T", "")
                    onSuccess(Future(blocking(sessions.validActionToken(authKey, t)))):
                      case false =>
                        complete(
                          StatusCodes.Unauthorized,
                          HttpEntity(ContentTypes.`text/plain(UTF-8)`, "Unauthorized")
                        )
                      case true =>
                        val ok = blocking(GReaderService.renameTag(ds, userId, m))
                        if ok then complete(StatusCodes.OK) else complete(StatusCodes.BadRequest),
              path("reader" / "api" / "0" / "disable-tag"):
                post:
                  entity(as[String]): raw =>
                    val m = foldFormMap(parseUrlEncoded(raw))
                    val t = m.getOrElse("T", "")
                    val s = m.getOrElse("s", "")
                    onSuccess(Future(blocking(sessions.validActionToken(authKey, t)))):
                      case false =>
                        complete(
                          StatusCodes.Unauthorized,
                          HttpEntity(ContentTypes.`text/plain(UTF-8)`, "Unauthorized")
                        )
                      case true =>
                        val ok = blocking(GReaderService.disableTag(ds, userId, s))
                        if ok then complete(StatusCodes.OK) else complete(StatusCodes.BadRequest)
            )
        )

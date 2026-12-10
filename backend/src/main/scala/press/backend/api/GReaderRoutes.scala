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
import press.backend.metrics.PressMetrics
import java.util.UUID
import javax.sql.DataSource
import org.slf4j.LoggerFactory
import scala.concurrent.ExecutionContext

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

  private def formValues(pairs: List[(String, String)], key: String): List[String] =
    pairs.collect { case (k, v) if k == key => v }

  private def withGReaderUser(sessions: GReaderSessionStore, blockingEc: ExecutionContext): Directive1[(UUID, String)] =
    (extractRequest & optionalHeaderValueByName("Authorization")).tflatMap: (req, optHeader) =>
      optHeader match
        case None =>
          PressMetrics.current.recordGReaderAuthFailure()
          log.warn("greaderAuthFailure reason={}", "missing_authorization")
          reject(AuthenticationFailedRejection(CredentialsMissing, HttpChallenges.basic("greader")))
        case Some(h) =>
          val key = googleAuthKey(h)
          onSuccess(RouteBlocking.run(sessions.userIdForAuth(key))(using blockingEc)).flatMap:
            case None =>
              PressMetrics.current.recordGReaderAuthFailure()
              log.info("greaderAuthFailure reason={} path={}", "session_not_found", req.uri.path.toString)
              reject(AuthenticationFailedRejection(CredentialsRejected, HttpChallenges.basic("greader")))
            case Some((uid, authKey)) =>
              PressMetrics.current.recordGReaderAuthSuccess()
              provide((uid, authKey))

  private def unauthorizedText: Route =
    complete(StatusCodes.Unauthorized, HttpEntity(ContentTypes.`text/plain(UTF-8)`, "Unauthorized"))

  private def withValidActionTokenForm(
      sessions: GReaderSessionStore,
      authKey: String,
      blockingEc: ExecutionContext
  )(inner: (List[(String, String)], Map[String, String]) => Route): Route =
    entity(as[String]): raw =>
      val pairs = parseUrlEncoded(raw)
      val m = foldFormMap(pairs)
      val t = m.getOrElse("T", "")
      onSuccess(RouteBlocking.run(sessions.validActionToken(authKey, t))(using blockingEc)):
        case false => unauthorizedText
        case true => inner(pairs, m)

  private def completeJson(blockingEc: ExecutionContext)(work: => String): Route =
    onSuccess(RouteBlocking.run(work)(using blockingEc)): json =>
      complete(HttpEntity(ContentTypes.`application/json`, json))

  private def completeBool(blockingEc: ExecutionContext)(work: => Boolean): Route =
    onSuccess(RouteBlocking.run(work)(using blockingEc)): ok =>
      if ok then complete(StatusCodes.OK, HttpEntity(ContentTypes.`text/plain(UTF-8)`, "OK"))
      else complete(StatusCodes.BadRequest)

  def build(ds: DataSource, sessions: GReaderSessionStore, blockingEc: ExecutionContext): Route =
    def rb[A](body: => A) = RouteBlocking.run(body)(using blockingEc)
    pathPrefix("api"):
      pathPrefix("greader.php"):
        concat(
          path("accounts" / "ClientLogin"):
            concat(
              get:
                parameters("Email".?, "Passwd".?): (em, pw) =>
                  onSuccess(rb(GReaderService.clientLogin(ds, sessions, em.getOrElse(""), pw.getOrElse("")))): body =>
                    complete(HttpEntity(ContentTypes.`text/plain(UTF-8)`, body)),
              post:
                entity(as[String]): raw =>
                  val m = foldFormMap(parseUrlEncoded(raw))
                  onSuccess(
                    rb(
                      GReaderService.clientLogin(
                        ds,
                        sessions,
                        m.getOrElse("Email", ""),
                        m.getOrElse("Passwd", "")
                      )
                    )
                  ): body =>
                    complete(HttpEntity(ContentTypes.`text/plain(UTF-8)`, body))
            ),
          withGReaderUser(sessions, blockingEc): (userId, authKey) =>
            concat(
              path("reader" / "api" / "0" / "token"):
                get:
                  onSuccess(
                    rb:
                      sessions.mintActionToken(authKey) match
                        case None => Left(())
                        case Some(t) => Right(t)
                  ):
                    case Left(_) => unauthorizedText
                    case Right(t) =>
                      complete(HttpEntity(ContentTypes.`text/plain(UTF-8)`, t + "\n")),
              path("reader" / "api" / "0" / "user-info"):
                get:
                  parameters("output".?): _ =>
                    completeJson(blockingEc)(GReaderService.userInfoJson(ds, userId)),
              path("reader" / "api" / "0" / "tag" / "list"):
                get:
                  parameters("output".?): _ =>
                    completeJson(blockingEc)(GReaderService.tagListJson(ds, userId)),
              path("reader" / "api" / "0" / "subscription" / "list"):
                get:
                  parameters("output".?): _ =>
                    completeJson(blockingEc)(GReaderService.subscriptionListJson(ds, userId)),
              path("reader" / "api" / "0" / "unread-count"):
                get:
                  parameters("output".?, "all".?): (_, allP) =>
                    completeJson(blockingEc)(GReaderService.unreadCountJson(ds, userId, allP)),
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
                    completeJson(blockingEc)(GReaderService.streamItemsIdsJson(ds, userId, s, xt, ot, n, cont)),
              path("reader" / "api" / "0" / "stream" / "items" / "contents"):
                post:
                  withValidActionTokenForm(sessions, authKey, blockingEc): (pairs, _) =>
                    completeJson(blockingEc)(GReaderService.streamItemsContentsJson(ds, userId, formValues(pairs, "i"))),
              path("reader" / "api" / "0" / "edit-tag"):
                post:
                  withValidActionTokenForm(sessions, authKey, blockingEc): (pairs, _) =>
                    completeBool(blockingEc)(
                      GReaderService.editTag(
                        ds,
                        userId,
                        formValues(pairs, "i"),
                        formValues(pairs, "a").toSet,
                        formValues(pairs, "r").toSet
                      )
                    ),
              path("reader" / "api" / "0" / "mark-all-as-read"):
                post:
                  withValidActionTokenForm(sessions, authKey, blockingEc): (_, m) =>
                    val tsOpt = m.get("ts").map(_.trim).filter(_.nonEmpty).flatMap(_.toLongOption)
                    completeBool(blockingEc)(
                      GReaderService.markAllAsRead(ds, userId, m.getOrElse("s", ""), tsOpt)
                    ),
              path("reader" / "api" / "0" / "subscription" / "quickadd"):
                post:
                  parameters("quickadd".?): quickQuery =>
                    withValidActionTokenForm(sessions, authKey, blockingEc): (_, m) =>
                      val quickForm = m.getOrElse("quickadd", "").trim
                      val quick =
                        if quickForm.nonEmpty then quickForm
                        else quickQuery.getOrElse("").trim
                      completeJson(blockingEc)(GReaderService.quickAdd(ds, userId, quick)),
              path("reader" / "api" / "0" / "subscription" / "edit"):
                post:
                  withValidActionTokenForm(sessions, authKey, blockingEc): (_, m) =>
                    completeBool(blockingEc)(GReaderService.subscriptionEdit(ds, userId, m)),
              path("reader" / "api" / "0" / "subscription" / "import"):
                post:
                  entity(as[Array[Byte]]): bytes =>
                    completeBool(blockingEc)(GReaderService.importOpml(ds, userId, bytes)),
              path("reader" / "api" / "0" / "rename-tag"):
                post:
                  withValidActionTokenForm(sessions, authKey, blockingEc): (_, m) =>
                    completeBool(blockingEc)(GReaderService.renameTag(ds, userId, m)),
              path("reader" / "api" / "0" / "disable-tag"):
                post:
                  withValidActionTokenForm(sessions, authKey, blockingEc): (_, m) =>
                    completeBool(blockingEc)(GReaderService.disableTag(ds, userId, m.getOrElse("s", "")))
            )
        )

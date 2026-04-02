package press.backend.feed

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

object RssHttpFetch:
  private val client =
    HttpClient
      .newBuilder()
      .connectTimeout(Duration.ofSeconds(15))
      .followRedirects(HttpClient.Redirect.NORMAL)
      .build()

  def fetch(url: String): Either[String, Array[Byte]] =
    val trimmed = url.trim
    val uri =
      try URI.create(trimmed)
      catch case _: IllegalArgumentException => return Left("invalid URL")
    val scheme = Option(uri.getScheme).map(_.toLowerCase).getOrElse("")
    if scheme != "http" && scheme != "https" then Left("unsupported URL scheme")
    else
      val req =
        HttpRequest
          .newBuilder(uri)
          .timeout(Duration.ofSeconds(45))
          .header("User-Agent", "PRESS/0.1")
          .GET()
          .build()
      try
        val resp = client.send(req, HttpResponse.BodyHandlers.ofByteArray())
        val code = resp.statusCode()
        if code >= 200 && code < 300 then Right(resp.body())
        else Left(s"HTTP $code")
      catch
        case e: Exception => Left(Option(e.getMessage).filter(_.nonEmpty).getOrElse("fetch failed"))

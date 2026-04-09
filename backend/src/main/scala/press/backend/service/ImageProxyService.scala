package press.backend.service

import org.apache.pekko.http.scaladsl.model.ContentType
import org.apache.pekko.http.scaladsl.model.ContentTypes
import org.apache.pekko.http.scaladsl.model.StatusCode
import org.apache.pekko.http.scaladsl.model.StatusCodes
import press.backend.api.dto.ApiError
import press.backend.config.AppConfig
import press.backend.feed.ImageHttpFetch

object ImageProxyService:
  def proxy(cfg: AppConfig, rawUrl: String): Either[(StatusCode, ApiError), (Array[Byte], ContentType)] =
    if !cfg.imageProxyEnabled then
      Left((StatusCodes.Forbidden, ApiError("image proxy is disabled", Some("PROXY_DISABLED"))))
    else
      ImageHttpFetch.fetchImage(rawUrl) match
        case Left(msg) =>
          Left((StatusCodes.ServiceUnavailable, ApiError(msg, Some("UPSTREAM_ERROR"))))
        case Right((bytes, mediaTypeRaw)) =>
          Right((bytes, contentTypeFromHeader(mediaTypeRaw)))

  private def contentTypeFromHeader(raw: String): ContentType =
    val main = raw.takeWhile(_ != ';').trim
    ContentType.parse(main) match
      case Right(ct) => ct
      case Left(_) => ContentTypes.`application/octet-stream`

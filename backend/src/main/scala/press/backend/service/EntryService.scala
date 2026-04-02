package press.backend.service

import press.backend.api.AuthUser
import press.backend.api.dto.ApiError
import press.backend.api.dto.MarkRequest
import press.backend.repository.jdbc.JdbcFeedEntryRepository

import javax.sql.DataSource
import scala.util.Using

object EntryService:
  private val synthetic = """^e-(\d+)-(\d+)$""".r

  def mark(ds: DataSource, auth: AuthUser, req: MarkRequest): Either[ApiError, Unit] =
    val read = req.read.getOrElse(true)
    val raw = req.id.trim
    Using.resource(ds.getConnection): c =>
      raw match
        case synthetic(entStr, subStr) =>
          (entStr.toLongOption, subStr.toLongOption) match
            case (Some(entryId), Some(subId)) =>
              if JdbcFeedEntryRepository.markEntryByEntryAndSubscription(c, auth.userId, subId, entryId, read) then
                Right(())
              else Left(ApiError("entry not found", Some("NOT_FOUND")))
            case _ => Left(ApiError("invalid entry id", Some("BAD_REQUEST")))
        case digits if digits.nonEmpty && digits.forall(_.isDigit) =>
          digits.toLongOption match
            case None => Left(ApiError("invalid entry id", Some("BAD_REQUEST")))
            case Some(statusId) =>
              if JdbcFeedEntryRepository.markEntryByStatusId(c, auth.userId, statusId, read) then Right(())
              else Left(ApiError("entry not found", Some("NOT_FOUND")))
        case _ => Left(ApiError("invalid entry id", Some("BAD_REQUEST")))

package press.backend.service

import press.backend.api.AuthUser
import press.backend.api.dto.ApiError
import press.backend.api.dto.Entry
import press.backend.api.dto.MarkRequest
import press.backend.api.dto.EntryMarkItem
import press.backend.api.dto.MultipleMarkRequest
import press.backend.api.dto.StarRequest
import press.backend.api.dto.TagRequest
import press.backend.repository.jdbc.EntryRef
import press.backend.repository.jdbc.JdbcFeedEntryRepository
import press.backend.repository.jdbc.ResourceId
import press.backend.realtime.UiUpdateNotifier

import java.util.UUID
import javax.sql.DataSource
import scala.util.Using

object EntryService:

  def getEntry(ds: DataSource, auth: AuthUser, rawId: String): Either[ApiError, Entry] =
    Using.resource(ds.getConnection): c =>
      JdbcFeedEntryRepository.findEntryForUser(c, auth.userId, rawId) match
        case None => Left(ApiError("entry not found", Some("NOT_FOUND")))
        case Some(e) => Right(e)

  def markMultiple(ds: DataSource, auth: AuthUser, req: MultipleMarkRequest): Either[ApiError, Unit] =
    def loop(xs: List[EntryMarkItem]): Either[ApiError, Unit] =
      xs match
        case Nil => Right(())
        case h :: t =>
          mark(ds, auth, MarkRequest(h.id, Some(h.read), None, None, None, None)) match
            case Left(e) => Left(e)
            case Right(_) => loop(t)
    loop(req.requests) match
      case Right(()) =>
        UiUpdateNotifier.publishTreeAndEntries(auth.userId, "entry.markMultiple")
        Right(())
      case Left(err) => Left(err)

  def star(ds: DataSource, auth: AuthUser, req: StarRequest): Either[ApiError, Unit] =
    ResourceId.parse(req.feedId) match
      case None => Left(ApiError("invalid feedId", Some("BAD_REQUEST")))
      case Some(parsedFeedId) =>
        Using.resource(ds.getConnection): c =>
          EntryRef.parse(req.id) match
            case Some(EntryRef.Synthetic(entryId, subId)) =>
              if subId != parsedFeedId then Left(ApiError("feedId mismatch", Some("BAD_REQUEST")))
              else if JdbcFeedEntryRepository.setStarredForUserSubEntry(
                  c,
                  auth.userId,
                  subId,
                  entryId,
                  req.starred
                )
              then
                UiUpdateNotifier.publishEntries(auth.userId, "entry.star")
                Right(())
              else Left(ApiError("entry not found", Some("NOT_FOUND")))
            case Some(EntryRef.Status(statusId)) =>
              if JdbcFeedEntryRepository.setStarredByStatusId(
                  c,
                  auth.userId,
                  parsedFeedId,
                  statusId,
                  req.starred
                )
              then
                UiUpdateNotifier.publishEntries(auth.userId, "entry.star")
                Right(())
              else Left(ApiError("entry not found", Some("NOT_FOUND")))
            case None => Left(ApiError("invalid entry id", Some("BAD_REQUEST")))

  def listTags(ds: DataSource, auth: AuthUser): List[String] =
    Using.resource(ds.getConnection): c =>
      JdbcFeedEntryRepository.listDistinctTagsForUser(c, auth.userId)

  def tag(ds: DataSource, auth: AuthUser, req: TagRequest): Either[ApiError, Unit] =
    Using.resource(ds.getConnection): c =>
      resolveEntryIdForTag(c, auth.userId, req.entryId) match
        case Left(e) => Left(e)
        case Right(entryId) =>
          val unique =
            req.tags
              .map(_.trim)
              .filter(_.nonEmpty)
              .foldLeft(List.empty[String]): (acc, t) =>
                if acc.contains(t) then acc else acc :+ t
          JdbcFeedEntryRepository.replaceTagsForUserEntry(c, auth.userId, entryId, unique)
          UiUpdateNotifier.publishEntries(auth.userId, "entry.tag")
          Right(())

  private def resolveEntryIdForTag(
      c: java.sql.Connection,
      userId: UUID,
      raw: String
  ): Either[ApiError, Long] =
    EntryRef.parse(raw) match
      case Some(EntryRef.Synthetic(eid, _)) =>
        if JdbcFeedEntryRepository.entryVisibleToUser(c, userId, eid) then Right(eid)
        else Left(ApiError("entry not found", Some("NOT_FOUND")))
      case Some(EntryRef.Status(numeric)) =>
        JdbcFeedEntryRepository.findEntryIdByStatusId(c, userId, numeric) match
          case Some(eid) => Right(eid)
          case None =>
            if JdbcFeedEntryRepository.entryVisibleToUser(c, userId, numeric) then Right(numeric)
            else Left(ApiError("entry not found", Some("NOT_FOUND")))
      case None => Left(ApiError("invalid entry id", Some("BAD_REQUEST")))

  def mark(ds: DataSource, auth: AuthUser, req: MarkRequest): Either[ApiError, Unit] =
    val read = req.read.getOrElse(true)
    Using.resource(ds.getConnection): c =>
      EntryRef.parse(req.id) match
        case Some(EntryRef.Synthetic(entryId, subId)) =>
          if JdbcFeedEntryRepository.markEntryByEntryAndSubscription(c, auth.userId, subId, entryId, read) then
            press.backend.cache.PressCache.current.invalidateUnreadStatsForSubscription(auth.userId, subId)
            UiUpdateNotifier.publishTreeAndEntries(auth.userId, "entry.mark")
            Right(())
          else Left(ApiError("entry not found", Some("NOT_FOUND")))
        case Some(EntryRef.Status(statusId)) =>
          if JdbcFeedEntryRepository.markEntryByStatusId(c, auth.userId, statusId, read) then
            JdbcFeedEntryRepository.findSubscriptionIdByStatusId(c, auth.userId, statusId) match
              case Some(subId) =>
                press.backend.cache.PressCache.current.invalidateUnreadStatsForSubscription(auth.userId, subId)
              case None =>
                press.backend.cache.PressCache.current.invalidateUnreadStats(auth.userId)
            UiUpdateNotifier.publishTreeAndEntries(auth.userId, "entry.mark")
            Right(())
          else Left(ApiError("entry not found", Some("NOT_FOUND")))
        case None => Left(ApiError("invalid entry id", Some("BAD_REQUEST")))

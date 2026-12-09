package press.backend.repository.jdbc

import java.util.UUID

enum EntryRef:
  case Synthetic(entryId: Long, subscriptionId: UUID)
  case Status(id: Long)

  def wireId: String = this match
    case EntryRef.Synthetic(entryId, subscriptionId) => s"e-$entryId-${subscriptionId.toString}"
    case EntryRef.Status(id) => id.toString

object EntryRef:
  private val SyntheticPattern =
    """^e-(\d+)-([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})$""".r

  def parse(raw: String): Option[EntryRef] =
    raw.trim match
      case SyntheticPattern(entryStr, subStr) =>
        for
          entryId <- entryStr.toLongOption
          subId <- ResourceId.parse(subStr)
        yield EntryRef.Synthetic(entryId, subId)
      case digits if digits.nonEmpty && digits.forall(_.isDigit) =>
        digits.toLongOption.map(EntryRef.Status.apply)
      case _ =>
        None

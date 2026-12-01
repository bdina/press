package press.backend.repository.jdbc

enum EntryRef:
  case Synthetic(entryId: Long, subscriptionId: Long)
  case Status(id: Long)

  def wireId: String = this match
    case EntryRef.Synthetic(entryId, subscriptionId) => s"e-$entryId-$subscriptionId"
    case EntryRef.Status(id) => id.toString

object EntryRef:
  private val SyntheticPattern = """^e-(\d+)-(\d+)$""".r

  def parse(raw: String): Option[EntryRef] =
    raw.trim match
      case SyntheticPattern(entryStr, subStr) =>
        for
          entryId <- entryStr.toLongOption
          subId <- subStr.toLongOption
        yield EntryRef.Synthetic(entryId, subId)
      case digits if digits.nonEmpty && digits.forall(_.isDigit) =>
        digits.toLongOption.map(EntryRef.Status.apply)
      case _ =>
        None

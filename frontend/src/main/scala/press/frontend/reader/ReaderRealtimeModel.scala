package press.frontend.reader

import scala.util.Try
import ujson.*

object ReaderRealtimeModel:
  val sseEventDebounceMs: Double = 220.0
  val sseReconnectAfterOpenMs: Double = 1200.0
  val sseReconnectAfterTokenMs: Double = 1500.0

  def parseUiUpdateSignal(raw: String): Option[(Boolean, Boolean)] =
    Try(read(raw)).toOption.flatMap:
      case o: Obj =>
        val treeChanged = o.obj.get("treeChanged").exists(_.bool)
        val entriesChanged = o.obj.get("entriesChanged").exists(_.bool)
        val heartbeat = o.obj.get("heartbeat").exists(_.bool)
        if heartbeat then None else Some((treeChanged, entriesChanged))
      case _ => None

package press.backend.feed

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

object LimitedBodyReader:
  def readAll(inputStream: InputStream, maxBytesInclusive: Int): Either[String, Array[Byte]] =
    if maxBytesInclusive < 0 then Left("invalid max body size")
    else
      try
        val out = new ByteArrayOutputStream(8192.min(maxBytesInclusive.max(1)))
        val buf = new Array[Byte](8192)
        var total = 0
        var r = inputStream.read(buf)
        while r >= 0 do
          if total.toLong + r > maxBytesInclusive then
            return Left(s"response too large (max $maxBytesInclusive bytes)")
          out.write(buf, 0, r)
          total += r
          r = inputStream.read(buf)
        Right(out.toByteArray)
      finally
        try inputStream.close()
        catch case _: Exception => ()

  def discard(inputStream: InputStream): Unit =
    try
      val _ = inputStream.transferTo(OutputStream.nullOutputStream())
    catch case _: Exception => ()
    finally
      try inputStream.close()
      catch case _: Exception => ()

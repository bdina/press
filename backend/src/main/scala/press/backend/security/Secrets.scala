package press.backend.security

import java.security.SecureRandom
import java.util.Base64

object Secrets:
  private val rnd = new SecureRandom

  def readerApiPassword(): String =
    val bytes = Array.ofDim[Byte](24)
    rnd.nextBytes(bytes)
    Base64.getUrlEncoder.withoutPadding.encodeToString(bytes)

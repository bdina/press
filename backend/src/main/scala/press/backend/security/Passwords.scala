package press.backend.security

import java.security.SecureRandom
import java.security.MessageDigest
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

object Passwords:
  val iterations: Int = 310_000
  private val keyLengthBits = 256

  def hash(password: String): (Array[Byte], Array[Byte]) =
    val salt = Array.ofDim[Byte](16)
    SecureRandom().nextBytes(salt)
    val derived = pbkdf2(password.toCharArray, salt)
    (derived, salt)

  def verify(password: String, expectedHash: Array[Byte], salt: Array[Byte]): Boolean =
    val trial = pbkdf2(password.toCharArray, salt)
    MessageDigest.isEqual(trial, expectedHash)

  private def pbkdf2(password: Array[Char], salt: Array[Byte]): Array[Byte] =
    val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
    val spec = new PBEKeySpec(password, salt, iterations, keyLengthBits)
    factory.generateSecret(spec).getEncoded

package press.backend.api

final case class AuthUser(userId: Long, name: String, isAdmin: Boolean, passwordChangeRequired: Boolean)

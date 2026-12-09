package press.backend.api

import java.util.UUID

final case class AuthUser(userId: UUID, name: String, isAdmin: Boolean, passwordChangeRequired: Boolean)

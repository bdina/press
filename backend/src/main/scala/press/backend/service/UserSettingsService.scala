package press.backend.service

import press.backend.api.AuthUser
import press.backend.api.dto.ApiError
import press.backend.api.dto.Settings
import press.backend.repository.jdbc.JdbcUserSettingsRepository
import javax.sql.DataSource
import scala.util.Using

object UserSettingsService:
  private val MinPreviewAutoReadDelaySeconds = 1
  private val MaxPreviewAutoReadDelaySeconds = 600
  private val MinPreviewMaxChars = 100
  private val MaxPreviewMaxChars = 100000

  def get(ds: DataSource, auth: AuthUser): Settings =
    press.backend.cache.PressCache.current.userSettings.get(auth.userId) match
      case Some(s) => s
      case None =>
        val s = Using.resource(ds.getConnection): c =>
          JdbcUserSettingsRepository.load(c, auth.userId).getOrElse(Settings.defaultStored)
        press.backend.cache.PressCache.current.userSettings.put(auth.userId, s)
        s

  def save(ds: DataSource, auth: AuthUser, body: Settings): Either[ApiError, Unit] =
    if body.previewAutoReadDelaySeconds < MinPreviewAutoReadDelaySeconds ||
        body.previewAutoReadDelaySeconds > MaxPreviewAutoReadDelaySeconds
    then
      Left(
        ApiError(
          s"previewAutoReadDelaySeconds must be between $MinPreviewAutoReadDelaySeconds and $MaxPreviewAutoReadDelaySeconds",
          Some("VALIDATION")
        )
      )
    else if body.previewMaxChars < MinPreviewMaxChars || body.previewMaxChars > MaxPreviewMaxChars then
      Left(
        ApiError(
          s"previewMaxChars must be between $MinPreviewMaxChars and $MaxPreviewMaxChars",
          Some("VALIDATION")
        )
      )
    else if body.treeRootLabel.exists(_.length > 512) then
      Left(ApiError("treeRootLabel must be at most 512 characters", Some("VALIDATION")))
    else
    Using.resource(ds.getConnection): c =>
      if JdbcUserSettingsRepository.load(c, auth.userId).isEmpty then
        Left(ApiError("user settings not found", Some("SETTINGS")))
      else
        JdbcUserSettingsRepository.save(c, body, auth.userId)
        press.backend.cache.PressCache.current.invalidateUserSettings(auth.userId)
        press.backend.cache.PressCache.current.invalidateCategoryTree(auth.userId)
        Right(())

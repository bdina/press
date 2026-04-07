ALTER TABLE press_user ADD COLUMN reader_api_password_hash VARBINARY(1024);
ALTER TABLE press_user ADD COLUMN reader_api_salt VARBINARY(256);

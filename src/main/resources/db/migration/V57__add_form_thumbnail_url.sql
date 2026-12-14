ALTER TABLE forms ADD COLUMN IF NOT EXISTS thumbnail_url VARCHAR(2048);

ALTER TABLE users ALTER COLUMN profile_image SET DEFAULT '';
UPDATE users SET profile_image = '' WHERE profile_image IS NULL;
ALTER TABLE users ALTER COLUMN profile_image DROP NOT NULL;

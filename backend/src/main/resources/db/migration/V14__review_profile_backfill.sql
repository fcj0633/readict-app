-- First activation only. Run with the nine review tables empty and legacy favorite writes stopped.
-- The bootstrap is strict: an existing profile must not be overwritten or reset to NEW.
INSERT INTO review_profile (favorite_id, user_id, lifecycle, favorite_created_at, revision)
SELECT id, user_id, 'NEW', created_at, 1
FROM user_favorite_word;

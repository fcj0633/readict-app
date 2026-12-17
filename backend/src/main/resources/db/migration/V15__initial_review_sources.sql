-- Existing groups and all due groups use the unfiltered scope.
ALTER TABLE review_group
  ADD COLUMN initial_source_keys VARCHAR(4159) CHARACTER SET ascii COLLATE ascii_bin NULL,
  ADD CONSTRAINT ck_rg_initial_sources CHECK (
    initial_source_keys IS NULL OR (kind = 'INITIAL' AND CHAR_LENGTH(initial_source_keys) >= 64)
  );

CREATE TABLE sentence_translation (
 id BINARY(16) PRIMARY KEY, user_id BINARY(16) NOT NULL, cache_key BINARY(32) NOT NULL,
 provider VARCHAR(32) NOT NULL, model VARCHAR(64) NOT NULL, policy_version VARCHAR(32) NOT NULL,
 source_lang VARCHAR(8) NOT NULL, target_lang VARCHAR(8) NOT NULL,
 source_text TEXT NOT NULL, translated_text TEXT NOT NULL,
 translated_at DATETIME(3) NOT NULL, expires_at DATETIME(3) NOT NULL,
 UNIQUE KEY uq_translation_user_cache(user_id,cache_key), KEY ix_translation_expiry(expires_at),
 CONSTRAINT fk_translation_user FOREIGN KEY(user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE translation_request (
 user_id BINARY(16) NOT NULL, request_id BINARY(16) NOT NULL,
 request_hash BINARY(32) NOT NULL, cache_key BINARY(32) NOT NULL,
 state VARCHAR(16) NOT NULL, translation_id BINARY(16) NULL, error_code VARCHAR(64) NULL,
 created_at DATETIME(3) NOT NULL, updated_at DATETIME(3) NOT NULL, expires_at DATETIME(3) NOT NULL,
 PRIMARY KEY(user_id,request_id), KEY ix_translation_request_expiry(expires_at),
 CONSTRAINT fk_translation_request_user FOREIGN KEY(user_id) REFERENCES app_user(id),
 CONSTRAINT fk_translation_request_result FOREIGN KEY(translation_id) REFERENCES sentence_translation(id) ON DELETE SET NULL,
 CONSTRAINT ck_translation_request_state CHECK(state IN ('IN_PROGRESS','SUCCESS','FAILED','UNKNOWN'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

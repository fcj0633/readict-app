-- Readict vocabulary review: 06 data model, verified in RV-DEV-01.
-- Phase 1 of activation: establish schema before the first-lifecycle backfill.
-- Existing app_user and user_favorite_word are defined by V2 and V9.

CREATE TABLE review_user_state (
  user_id BINARY(16) NOT NULL,
  zone_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
  auto_audio BOOLEAN NOT NULL DEFAULT TRUE,
  version BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (user_id),
  CONSTRAINT fk_rus_user FOREIGN KEY (user_id) REFERENCES app_user(id),
  CONSTRAINT ck_rus_version CHECK (version >= 0),
  CONSTRAINT ck_rus_audio CHECK (auto_audio IN (0,1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

-- Durable lifecycle identity, deliberately not FK to physically deleted favorite.
CREATE TABLE review_profile (
  favorite_id BINARY(16) NOT NULL,
  user_id BINARY(16) NOT NULL,
  lifecycle VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  favorite_created_at DATETIME(3) NOT NULL,
  first_completed_at DATETIME(3) NULL,
  first_completion_event_id BINARY(16) NULL,
  revoked_at DATETIME(3) NULL,
  revision BIGINT NOT NULL DEFAULT 1,
  PRIMARY KEY (favorite_id),
  UNIQUE KEY uk_rp_owner (user_id,favorite_id),
  KEY ix_rp_user_life (user_id,revoked_at,lifecycle,favorite_created_at,favorite_id),
  CONSTRAINT fk_rp_user FOREIGN KEY (user_id) REFERENCES app_user(id),
  CONSTRAINT ck_rp_lifecycle CHECK (
    (lifecycle='NEW' AND first_completed_at IS NULL AND first_completion_event_id IS NULL)
    OR (lifecycle='LEARNED' AND first_completed_at IS NOT NULL AND first_completion_event_id IS NOT NULL)),
  CONSTRAINT ck_rp_rev CHECK (revision >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE review_task (
  id BINARY(16) NOT NULL,
  user_id BINARY(16) NOT NULL,
  favorite_id BINARY(16) NOT NULL,
  kind VARCHAR(7) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  -- 0 reserved for INITIAL; DUE starts at 1.
  plan_generation BIGINT NOT NULL,
  original_due_at DATETIME(3) NULL,
  phase VARCHAR(2) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  status VARCHAR(10) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  first_rating TINYINT NULL,
  first_observed_at DATETIME(3) NULL,
  first_event_id BINARY(16) NULL,
  eligibility VARCHAR(9) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'UNCHECKED',
  -- array of distinct stable reason codes; empty for non-BLOCKED
  block_reasons JSON NOT NULL,
  eligibility_basis JSON NULL,
  checked_at DATETIME(3) NULL,
  completed_event_id BINARY(16) NULL,
  completed_at DATETIME(3) NULL,
  canceled_at DATETIME(3) NULL,
  revision BIGINT NOT NULL DEFAULT 1,
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  open_favorite_id BINARY(16) GENERATED ALWAYS AS
    (CASE WHEN status='OPEN' THEN favorite_id ELSE NULL END) STORED,
  PRIMARY KEY (id),
  UNIQUE KEY uk_rt_owner (user_id,id,favorite_id),
  UNIQUE KEY uk_rt_obligation (favorite_id,plan_generation),
  UNIQUE KEY uk_rt_open (user_id,open_favorite_id),
  KEY ix_rt_due (user_id,kind,status,original_due_at,favorite_id),
  KEY ix_rt_eligibility (user_id,status,eligibility,checked_at,id),
  CONSTRAINT fk_rt_profile FOREIGN KEY (user_id,favorite_id)
    REFERENCES review_profile(user_id,favorite_id),
  CONSTRAINT ck_rt_kind CHECK (
    (kind='INITIAL' AND plan_generation=0 AND original_due_at IS NULL AND phase IN ('N1','N2','N3'))
    OR (kind='DUE' AND plan_generation>=1 AND original_due_at IS NOT NULL AND phase IN ('O1','O2','O3'))),
  CONSTRAINT ck_rt_status CHECK (
    (status='OPEN' AND completed_event_id IS NULL AND completed_at IS NULL AND canceled_at IS NULL)
    OR (status='COMPLETED' AND completed_event_id IS NOT NULL AND completed_at IS NOT NULL AND canceled_at IS NULL)
    OR (status='CANCELED' AND completed_event_id IS NULL AND completed_at IS NULL AND canceled_at IS NOT NULL)),
  CONSTRAINT ck_rt_first CHECK (
    (first_rating IS NULL AND first_observed_at IS NULL AND first_event_id IS NULL)
    OR (kind='DUE' AND first_rating IS NOT NULL AND first_rating IN (1,3)
        AND first_observed_at IS NOT NULL AND first_event_id IS NOT NULL)),
  CONSTRAINT ck_rt_phase_rating CHECK (
    (kind='INITIAL' AND first_rating IS NULL)
    OR (kind='DUE' AND phase='O1' AND
         ((status='COMPLETED' AND first_rating IS NOT NULL AND first_rating=3)
           OR (status<>'COMPLETED' AND first_rating IS NULL)))
    OR (kind='DUE' AND phase IN ('O2','O3') AND first_rating IS NOT NULL AND first_rating=1)),
  CONSTRAINT ck_rt_completed_phase CHECK (status<>'COMPLETED' OR phase IN ('N3','O1','O3')),
  CONSTRAINT ck_rt_eligibility CHECK (
    JSON_TYPE(block_reasons)='ARRAY' AND
    ((eligibility='BLOCKED' AND JSON_LENGTH(block_reasons)>0 AND eligibility_basis IS NOT NULL AND checked_at IS NOT NULL)
    OR (eligibility='READY' AND JSON_LENGTH(block_reasons)=0 AND eligibility_basis IS NOT NULL AND checked_at IS NOT NULL)
    OR (eligibility='UNCHECKED' AND JSON_LENGTH(block_reasons)=0))),
  CONSTRAINT ck_rt_rev CHECK (revision>=1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE review_plan (
  favorite_id BINARY(16) NOT NULL,
  user_id BINARY(16) NOT NULL,
  generation BIGINT NOT NULL,
  model_version VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  due_policy_version VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  stability DOUBLE NOT NULL,
  difficulty DOUBLE NOT NULL,
  model_state VARCHAR(10) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  model_step INT NULL,
  model_card_id INT NOT NULL,
  last_review_at DATETIME(3) NOT NULL,
  raw_due_at DATETIME(3) NOT NULL,
  actual_due_at DATETIME(3) NOT NULL,
  last_completion_event_id BINARY(16) NOT NULL,
  revision BIGINT NOT NULL DEFAULT 1,
  updated_at DATETIME(3) NOT NULL,
  PRIMARY KEY (favorite_id),
  KEY ix_rpl_due (user_id,actual_due_at,favorite_id),
  CONSTRAINT fk_rpl_profile FOREIGN KEY (user_id,favorite_id)
    REFERENCES review_profile(user_id,favorite_id),
  CONSTRAINT ck_rpl_gen CHECK (generation>=1 AND revision>=1),
  CONSTRAINT ck_rpl_model CHECK (stability>=0.001 AND difficulty>=1 AND difficulty<=10
    AND model_state='REVIEW' AND model_step IS NULL AND model_card_id=1),
  CONSTRAINT ck_rpl_time CHECK (raw_due_at>last_review_at AND actual_due_at>last_review_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE review_group (
  id BINARY(16) NOT NULL,
  user_id BINARY(16) NOT NULL,
  kind VARCHAR(7) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  status VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  original_size TINYINT NOT NULL,
  practice_seq BIGINT NOT NULL DEFAULT 0,
  error_count BIGINT NOT NULL DEFAULT 0,
  wait_high_water BIGINT NOT NULL,
  -- A selected but not yet published slot has task and no exercise.
  slot_task_id BINARY(16) NULL,
  slot_exercise_id BINARY(16) NULL,
  slot_revision BIGINT NOT NULL DEFAULT 0,
  revision BIGINT NOT NULL DEFAULT 1,
  outcome VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NULL,
  settlement_json JSON NULL,
  ended_at DATETIME(3) NULL,
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  active_kind VARCHAR(7) CHARACTER SET ascii COLLATE ascii_bin GENERATED ALWAYS AS
    (CASE WHEN status IN ('ACTIVE','PAUSED') THEN kind ELSE NULL END) STORED,
  PRIMARY KEY (id),
  UNIQUE KEY uk_rg_owner (user_id,id),
  UNIQUE KEY uk_rg_active_kind (user_id,active_kind),
  KEY ix_rg_history (user_id,ended_at,id),
  CONSTRAINT fk_rg_user FOREIGN KEY (user_id) REFERENCES app_user(id),
  CONSTRAINT ck_rg_kind CHECK (kind IN ('INITIAL','DUE')),
  CONSTRAINT ck_rg_count CHECK (original_size BETWEEN 1 AND 10 AND practice_seq>=0
    AND error_count BETWEEN 0 AND practice_seq AND wait_high_water>=original_size),
  CONSTRAINT ck_rg_slot CHECK ((slot_task_id IS NOT NULL OR slot_exercise_id IS NULL)
    AND slot_revision>=0 AND revision>=1),
  CONSTRAINT ck_rg_state CHECK (
    (status IN ('ACTIVE','PAUSED') AND outcome IS NULL AND settlement_json IS NULL AND ended_at IS NULL)
    OR (status='TERMINAL' AND outcome IS NOT NULL AND outcome IN ('COMPLETE','PARTIAL','SYSTEM_BLOCKED','INVALID')
       AND settlement_json IS NOT NULL AND ended_at IS NOT NULL
       AND slot_task_id IS NULL AND slot_exercise_id IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE review_group_member (
  group_id BINARY(16) NOT NULL,
  task_id BINARY(16) NOT NULL,
  user_id BINARY(16) NOT NULL,
  favorite_id BINARY(16) NOT NULL,
  initial_position TINYINT NOT NULL,
  wait_order BIGINT NOT NULL,
  last_practice_seq BIGINT NULL,
  disposition VARCHAR(7) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  -- 1 only for WAITING members of a nonterminal group, including BLOCKED.
  holds_task BOOLEAN NOT NULL,
  active_task_id BINARY(16) GENERATED ALWAYS AS
    (CASE WHEN holds_task=1 THEN task_id ELSE NULL END) STORED,
  PRIMARY KEY (group_id,task_id),
  UNIQUE KEY uk_rgm_binding (user_id,group_id,task_id,favorite_id),
  UNIQUE KEY uk_rgm_position (group_id,initial_position),
  UNIQUE KEY uk_rgm_favorite (group_id,favorite_id),
  UNIQUE KEY uk_rgm_wait (group_id,wait_order),
  UNIQUE KEY uk_rgm_active_task (user_id,active_task_id),
  KEY ix_rgm_cancel (user_id,favorite_id,group_id),
  CONSTRAINT fk_rgm_group FOREIGN KEY (user_id,group_id) REFERENCES review_group(user_id,id),
  CONSTRAINT fk_rgm_task FOREIGN KEY (user_id,task_id,favorite_id)
    REFERENCES review_task(user_id,id,favorite_id),
  CONSTRAINT ck_rgm_position CHECK (initial_position BETWEEN 1 AND 10
    AND wait_order>=1 AND (last_practice_seq IS NULL OR last_practice_seq>=1)),
  CONSTRAINT ck_rgm_state CHECK (disposition IN ('WAITING','DONE','REMOVED')
    AND holds_task IN (0,1) AND (holds_task=0 OR disposition='WAITING'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE review_exercise (
  id BINARY(16) NOT NULL,
  user_id BINARY(16) NOT NULL,
  group_id BINARY(16) NOT NULL,
  task_id BINARY(16) NOT NULL,
  favorite_id BINARY(16) NOT NULL,
  phase VARCHAR(2) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  status VARCHAR(11) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  question_type VARCHAR(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  fallback_reason VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
  dataset_id BINARY(16) NOT NULL,
  active_version BIGINT NOT NULL,
  rule_version VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  slot_revision BIGINT NOT NULL,
  attempt_revision BIGINT NOT NULL DEFAULT 1,
  answer_revision BIGINT NOT NULL DEFAULT 0,
  -- Versioned JSON, including fixed option ordering and server-only source refs.
  -- Cleared on CONFIRMED/INVALID in same transaction; no private example text.
  frozen_payload JSON NULL,
  correct_option_id BINARY(16) NULL,
  example_id BINARY(16) NULL,
  example_digest BINARY(32) NULL,
  selected_option_id BINARY(16) NULL,
  provisional_result VARCHAR(4) CHARACTER SET ascii COLLATE ascii_bin NULL,
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  closed_at DATETIME(3) NULL,
  live_group_id BINARY(16) GENERATED ALWAYS AS
    (CASE WHEN status IN ('UNANSWERED','REVEALED') THEN group_id ELSE NULL END) STORED,
  PRIMARY KEY (id),
  UNIQUE KEY uk_re_binding (user_id,id,group_id,task_id,favorite_id),
  UNIQUE KEY uk_re_live_group (user_id,live_group_id),
  KEY ix_re_favorite (user_id,favorite_id,status),
  CONSTRAINT fk_re_member FOREIGN KEY (user_id,group_id,task_id,favorite_id)
    REFERENCES review_group_member(user_id,group_id,task_id,favorite_id),
  CONSTRAINT ck_re_phase CHECK (phase IN ('N1','N2','N3','O1','O2','O3')),
  CONSTRAINT ck_re_type CHECK (question_type IN ('CHOICE','CONTEXT_RECALL','FREE_RECALL','FALLBACK_RECALL')),
  CONSTRAINT ck_re_version CHECK (active_version>=1 AND slot_revision>=1
    AND attempt_revision>=1 AND answer_revision>=0),
  CONSTRAINT ck_re_state CHECK (
    (status='UNANSWERED' AND frozen_payload IS NOT NULL AND provisional_result IS NULL AND closed_at IS NULL
        AND selected_option_id IS NULL)
    OR (status='REVEALED' AND frozen_payload IS NOT NULL AND provisional_result IS NOT NULL
        AND provisional_result IN ('PASS','FAIL') AND closed_at IS NULL AND answer_revision>=1)
    OR (status IN ('CONFIRMED','INVALID') AND frozen_payload IS NULL AND correct_option_id IS NULL
        AND example_id IS NULL AND example_digest IS NULL AND selected_option_id IS NULL
        AND provisional_result IS NULL AND closed_at IS NOT NULL)),
  CONSTRAINT ck_re_answer CHECK (
    (status IN ('CONFIRMED','INVALID')) OR
    (question_type='CHOICE' AND correct_option_id IS NOT NULL)
    OR (question_type<>'CHOICE' AND correct_option_id IS NULL AND selected_option_id IS NULL)),
  CONSTRAINT ck_re_example CHECK ((example_id IS NULL)=(example_digest IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

-- Each event is one formal practice. Completion facts are an optional part of
-- the same immutable row, not a second independent counter or event stream.
CREATE TABLE review_event (
  id BINARY(16) NOT NULL,
  user_id BINARY(16) NOT NULL,
  exercise_id BINARY(16) NOT NULL,
  group_id BINARY(16) NOT NULL,
  task_id BINARY(16) NOT NULL,
  favorite_id BINARY(16) NOT NULL,
  group_seq BIGINT NOT NULL,
  phase VARCHAR(2) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  result VARCHAR(4) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  attempt_revision BIGINT NOT NULL,
  answer_revision BIGINT NOT NULL,
  occurred_at DATETIME(3) NOT NULL,
  -- populated only on final formal practice; generation is NULL otherwise
  completion_kind VARCHAR(7) CHARACTER SET ascii COLLATE ascii_bin NULL,
  learning_date DATE NULL,
  learning_zone VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
  long_term_rating TINYINT NULL,
  observed_at DATETIME(3) NULL,
  produced_generation BIGINT NULL,
  -- typed versioned minimal model output (no text/answers); see design §5.8
  plan_snapshot JSON NULL,
  completion_task_id BINARY(16) GENERATED ALWAYS AS
    (CASE WHEN completion_kind IS NOT NULL THEN task_id ELSE NULL END) STORED,
  PRIMARY KEY (id),
  UNIQUE KEY uk_rev_exercise (exercise_id),
  UNIQUE KEY uk_rev_group_seq (group_id,group_seq),
  UNIQUE KEY uk_rev_completion (completion_task_id),
  UNIQUE KEY uk_rev_generation (favorite_id,produced_generation),
  KEY ix_rev_today (user_id,learning_date,completion_kind),
  KEY ix_rev_task (user_id,task_id,group_seq),
  CONSTRAINT fk_rev_exercise FOREIGN KEY (user_id,exercise_id,group_id,task_id,favorite_id)
    REFERENCES review_exercise(user_id,id,group_id,task_id,favorite_id),
  CONSTRAINT ck_rev_input CHECK (group_seq>=1 AND attempt_revision>=1 AND answer_revision>=1
    AND phase IN ('N1','N2','N3','O1','O2','O3') AND result IN ('PASS','FAIL')),
  CONSTRAINT ck_rev_completion CHECK (
    (completion_kind IS NULL AND learning_date IS NULL AND learning_zone IS NULL
      AND long_term_rating IS NULL AND observed_at IS NULL AND produced_generation IS NULL AND plan_snapshot IS NULL)
    OR (completion_kind IS NOT NULL AND completion_kind IN ('INITIAL','DUE') AND result='PASS'
      AND learning_date IS NOT NULL AND learning_zone IS NOT NULL AND long_term_rating IS NOT NULL
      AND long_term_rating IN (1,3) AND observed_at IS NOT NULL AND observed_at<=occurred_at
      AND produced_generation IS NOT NULL AND produced_generation>=1 AND plan_snapshot IS NOT NULL
      AND ((completion_kind='INITIAL' AND phase='N3' AND produced_generation=1 AND long_term_rating=3 AND observed_at=occurred_at)
      OR (completion_kind='DUE' AND produced_generation>=2
         AND ((phase='O1' AND long_term_rating=3 AND observed_at=occurred_at)
           OR (phase='O3' AND long_term_rating=1))))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

-- Generic review-only mutation confirmation. No private content or historical
-- response body; receipt must be sufficient to distinguish confirmed vs stale.
CREATE TABLE review_receipt (
  user_id BINARY(16) NOT NULL,
  request_id BINARY(16) NOT NULL,
  operation VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  request_hash BINARY(32) NOT NULL,
  group_id BINARY(16) NULL,
  task_id BINARY(16) NULL,
  exercise_id BINARY(16) NULL,
  formal_event_id BINARY(16) NULL,
  -- immutable minimal response facts: versioned, no answer/sentence/translation.
  confirmation_json JSON NOT NULL,
  confirmed_at DATETIME(3) NOT NULL,
  PRIMARY KEY (user_id,request_id),
  KEY ix_rr_event (formal_event_id),
  CONSTRAINT fk_rr_user FOREIGN KEY (user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

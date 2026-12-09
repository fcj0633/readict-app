ALTER TABLE dictionary_form_mapping
 DROP CHECK ck_dictionary_form_relation,
 ADD COLUMN identity_confirmed BOOLEAN NOT NULL DEFAULT FALSE AFTER priority,
 ADD CONSTRAINT ck_dictionary_form_relation CHECK(relation IN ('INFLECTION','REDIRECT','NAVIGATION')),
 ADD CONSTRAINT ck_dictionary_navigation_identity CHECK(relation<>'NAVIGATION' OR (identity_confirmed=FALSE AND priority=30));

-- Terms, privacy, FAQ and the other policy pages: one draft and any number of published versions per page and language.
CREATE TABLE page_versions (
    id        BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    page      VARCHAR(30)  NOT NULL,
    lang      CHAR(2)      NOT NULL,
    html      MEDIUMTEXT   NOT NULL,
    draft     BOOLEAN      NOT NULL,
    saved_by  BIGINT       NULL,
    saved_at  TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    -- At most one draft per page and language, enforced by the database.
    draft_key VARCHAR(40) AS (IF(draft, CONCAT(page, ':', lang), NULL)) STORED,
    UNIQUE KEY uq_page_draft (draft_key),
    KEY ix_page (page, lang, draft)
);

INSERT INTO settings (`key`, value, description) VALUES
    ('platform_name_en', 'Barq', 'The platform''s name in English, filled into the policy page templates'),
    ('platform_name_ar', 'برق', 'The platform''s name in Arabic, filled into the policy page templates'),
    ('support_contact', '', 'Email or phone shown in the policy page templates');

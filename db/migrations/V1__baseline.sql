-- Configuration and sign-in. Later steps add their tables in new migrations.

CREATE TABLE countries (
    code              CHAR(2)      NOT NULL PRIMARY KEY,
    name_en           VARCHAR(100) NOT NULL,
    name_ar           VARCHAR(100) NOT NULL,
    currency          CHAR(3)      NOT NULL,
    currency_decimals TINYINT      NOT NULL DEFAULT 2,
    calling_code      VARCHAR(4)   NOT NULL
);

CREATE TABLE settings (
    `key`       VARCHAR(100) NOT NULL PRIMARY KEY,
    value       VARCHAR(500) NOT NULL,
    description VARCHAR(255) NOT NULL
);

CREATE TABLE payment_methods (
    `key`      VARCHAR(30)  NOT NULL PRIMARY KEY,
    name_en    VARCHAR(100) NOT NULL,
    name_ar    VARCHAR(100) NOT NULL,
    online     BOOLEAN      NOT NULL,
    enabled    BOOLEAN      NOT NULL DEFAULT TRUE,
    sort_order INT          NOT NULL DEFAULT 0
);

-- Which methods a country offers.
CREATE TABLE country_payment_methods (
    country_code CHAR(2)     NOT NULL,
    method_key   VARCHAR(30) NOT NULL,
    PRIMARY KEY (country_code, method_key),
    CONSTRAINT fk_cpm_country FOREIGN KEY (country_code) REFERENCES countries (code),
    CONSTRAINT fk_cpm_method FOREIGN KEY (method_key) REFERENCES payment_methods (`key`)
);

-- Customers and drivers have a phone; administrators have a username and password.
CREATE TABLE users (
    id            BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    phone         VARCHAR(20)  NULL UNIQUE,
    username      VARCHAR(64)  NULL UNIQUE,
    password_hash VARCHAR(100) NULL,
    full_name     VARCHAR(200) NULL,
    language      CHAR(2)      NOT NULL DEFAULT 'en',
    status        ENUM('ACTIVE','SUSPENDED') NOT NULL DEFAULT 'ACTIVE',
    created_at    TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- One person may be both a customer and a driver.
CREATE TABLE user_roles (
    user_id    BIGINT    NOT NULL,
    role       ENUM('CUSTOMER','DRIVER','ADMIN') NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (user_id, role),
    CONSTRAINT fk_user_roles_user FOREIGN KEY (user_id) REFERENCES users (id)
);

-- Only the SHA-256 of a token is stored. A session acts in exactly one role.
CREATE TABLE sessions (
    token_hash   CHAR(64)    NOT NULL PRIMARY KEY,
    user_id      BIGINT      NOT NULL,
    role         ENUM('CUSTOMER','DRIVER','ADMIN') NOT NULL,
    app_version  VARCHAR(40) NULL,
    created_at   TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    last_seen_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    INDEX idx_sessions_user (user_id, role),
    CONSTRAINT fk_sessions_user FOREIGN KEY (user_id) REFERENCES users (id)
);

CREATE TABLE telegram_links (
    phone            VARCHAR(20)  NOT NULL PRIMARY KEY,
    telegram_user_id BIGINT       NOT NULL UNIQUE,
    chat_id          BIGINT       NOT NULL,
    first_name       VARCHAR(100) NULL,
    last_name        VARCHAR(100) NULL
);

CREATE TABLE audit_log (
    id            BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
    actor_user_id BIGINT        NULL,
    action        VARCHAR(60)   NOT NULL,
    details       VARCHAR(1000) NULL,
    created_at    TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP
);

INSERT INTO countries (code, name_en, name_ar, currency, currency_decimals, calling_code) VALUES
    ('SA', 'Saudi Arabia', 'السعودية', 'SAR', 2, '966'),
    ('EG', 'Egypt',        'مصر',      'EGP', 2, '20'),
    ('DZ', 'Algeria',      'الجزائر',  'DZD', 2, '213');

INSERT INTO settings (`key`, value, description) VALUES
    ('active_country', 'SA', 'Country this deployment operates in (countries.code)'),
    ('session_cap', '5', 'Most sessions per user and role; the least recently used end at sign-in. 0 = no limit');

INSERT INTO payment_methods (`key`, name_en, name_ar, online, sort_order) VALUES
    ('cash',       'Cash',       'نقداً',      FALSE, 1),
    ('stripe',     'Stripe',     'سترايب',     TRUE,  2),
    ('myfatoorah', 'MyFatoorah', 'ماي فاتورة', TRUE,  3);

INSERT INTO country_payment_methods (country_code, method_key) VALUES
    ('SA', 'cash'), ('SA', 'stripe'), ('SA', 'myfatoorah'),
    ('EG', 'cash'), ('EG', 'stripe'), ('EG', 'myfatoorah'),
    ('DZ', 'cash');

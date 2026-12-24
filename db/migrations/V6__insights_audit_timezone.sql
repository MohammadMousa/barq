-- A time zone per country (reports show local hours and weeks) and a structured audit log.

ALTER TABLE countries ADD COLUMN timezone VARCHAR(40) NOT NULL DEFAULT 'UTC';
UPDATE countries SET timezone = 'Asia/Riyadh' WHERE code = 'SA';
UPDATE countries SET timezone = 'Africa/Cairo' WHERE code = 'EG';
UPDATE countries SET timezone = 'Africa/Algiers' WHERE code = 'DZ';

-- What an entry is about, in fields, so a screen can word it in any language. `details` stays for older entries.
ALTER TABLE audit_log
    ADD COLUMN subject_type VARCHAR(20) NULL,
    ADD COLUMN subject_id   BIGINT NULL,
    ADD COLUMN amount       DECIMAL(12,2) NULL,
    ADD COLUMN currency     CHAR(3) NULL,
    ADD COLUMN note         VARCHAR(500) NULL,
    ADD KEY ix_audit_time (created_at, id);

-- How the customer paid, as the provider names it.
ALTER TABLE payments ADD COLUMN brand VARCHAR(30) NULL;

-- What the customer sees names the way to pay, as the payment gateway words it.
UPDATE payment_methods SET name_en = 'Card (Visa, Mastercard)', name_ar = 'بطاقة (فيزا، ماستركارد)' WHERE `key` = 'stripe';
UPDATE payment_methods SET name_en = 'mada / Apple Pay', name_ar = 'مدى / Apple Pay' WHERE `key` = 'myfatoorah';

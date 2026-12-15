-- Parcel delivery, vehicle types and driver verification documents.

CREATE TABLE vehicle_types (
    `key`           VARCHAR(20)  NOT NULL PRIMARY KEY,
    name_en         VARCHAR(100) NOT NULL,
    name_ar         VARCHAR(100) NOT NULL,
    passengers      BOOLEAN      NOT NULL,
    parcels         BOOLEAN      NOT NULL,
    max_parcel_size ENUM('SMALL','MEDIUM','LARGE') NOT NULL,
    enabled         BOOLEAN      NOT NULL DEFAULT TRUE
);
INSERT INTO vehicle_types VALUES
    ('CAR',        'Car',        'سيارة',      TRUE,  TRUE, 'MEDIUM', TRUE),
    ('VAN',        'Van',        'فان',        TRUE,  TRUE, 'LARGE',  TRUE),
    ('MOTORCYCLE', 'Motorcycle', 'دراجة نارية', FALSE, TRUE, 'SMALL',  TRUE);

CREATE TABLE parcel_categories (
    `key`   VARCHAR(20)  NOT NULL PRIMARY KEY,
    name_en VARCHAR(100) NOT NULL,
    name_ar VARCHAR(100) NOT NULL,
    enabled BOOLEAN      NOT NULL DEFAULT TRUE
);
INSERT INTO parcel_categories (`key`, name_en, name_ar) VALUES
    ('DOCUMENTS', 'Documents', 'مستندات'),
    ('FOOD', 'Food', 'طعام'),
    ('CLOTHES', 'Clothes', 'ملابس'),
    ('ELECTRONICS', 'Electronics', 'إلكترونيات'),
    ('OTHER', 'Other', 'أخرى');

CREATE TABLE document_types (
    `key`    VARCHAR(30)  NOT NULL PRIMARY KEY,
    name_en  VARCHAR(100) NOT NULL,
    name_ar  VARCHAR(100) NOT NULL,
    required BOOLEAN      NOT NULL,
    enabled  BOOLEAN      NOT NULL DEFAULT TRUE
);
INSERT INTO document_types (`key`, name_en, name_ar, required) VALUES
    ('PROFILE_PHOTO', 'Profile photo', 'الصورة الشخصية', TRUE),
    ('IDENTITY', 'Identity document', 'بطاقة الهوية', TRUE),
    ('LICENSE', 'Driving license', 'رخصة القيادة', TRUE),
    ('REGISTRATION', 'Vehicle registration', 'رخصة المركبة', TRUE),
    ('INSURANCE', 'Vehicle insurance', 'تأمين المركبة', FALSE);

-- Kept in the database, so they are never reachable by a public address and are covered by its backups.
CREATE TABLE driver_documents (
    id          BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    driver_id   BIGINT       NOT NULL,
    type_key    VARCHAR(30)  NOT NULL,
    mime_type   VARCHAR(40)  NOT NULL,
    size_bytes  INT          NOT NULL,
    content     MEDIUMBLOB   NOT NULL,
    status      ENUM('PENDING','APPROVED','REJECTED') NOT NULL DEFAULT 'PENDING',
    note        VARCHAR(500) NULL,
    uploaded_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    reviewed_by BIGINT       NULL,
    reviewed_at TIMESTAMP(3) NULL,
    UNIQUE KEY uq_document (driver_id, type_key),
    CONSTRAINT fk_document_driver FOREIGN KEY (driver_id) REFERENCES driver_profiles (user_id),
    CONSTRAINT fk_document_type FOREIGN KEY (type_key) REFERENCES document_types (`key`)
);

ALTER TABLE driver_profiles
    MODIFY status ENUM('PENDING','APPROVED','REJECTED','SUSPENDED','NEEDS_INFO') NOT NULL DEFAULT 'PENDING',
    ADD COLUMN vehicle_type VARCHAR(20) NOT NULL DEFAULT 'CAR',
    ADD COLUMN review_note VARCHAR(500) NULL,
    ADD CONSTRAINT fk_driver_vehicle_type FOREIGN KEY (vehicle_type) REFERENCES vehicle_types (`key`);

ALTER TABLE ride_requests
    ADD COLUMN parcel_category VARCHAR(20) NULL,
    ADD COLUMN parcel_size ENUM('SMALL','MEDIUM','LARGE') NULL,
    ADD COLUMN parcel_description VARCHAR(255) NULL,
    ADD COLUMN recipient_name VARCHAR(100) NULL,
    ADD COLUMN recipient_phone VARCHAR(20) NULL;

-- For a ride, trips.start_code is asked at the start. For a parcel it is the recipient's code, asked at delivery.
ALTER TABLE trips ADD COLUMN delivered_at TIMESTAMP(3) NULL;

INSERT INTO settings (`key`, value, description) VALUES
    ('service_ride_enabled', 'true', 'Passenger rides are offered'),
    ('service_parcel_enabled', 'true', 'Parcel delivery is offered');

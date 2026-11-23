CREATE TABLE IF NOT EXISTS provinces (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    code VARCHAR(32) NOT NULL UNIQUE,
    name VARCHAR(100) NOT NULL UNIQUE
);

CREATE TABLE IF NOT EXISTS districts (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    province_id BIGINT NOT NULL,
    name VARCHAR(100) NOT NULL,
    UNIQUE KEY uq_district_province_name (province_id, name),
    CONSTRAINT fk_district_province FOREIGN KEY (province_id) REFERENCES provinces(id)
);

CREATE TABLE IF NOT EXISTS sectors (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    district_id BIGINT NOT NULL,
    name VARCHAR(100) NOT NULL,
    UNIQUE KEY uq_sector_district_name (district_id, name),
    CONSTRAINT fk_sector_district FOREIGN KEY (district_id) REFERENCES districts(id)
);

CREATE TABLE IF NOT EXISTS accounts (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    role ENUM('WORKER','HR','ADMIN') NOT NULL,
    username VARCHAR(80) NULL,
    email VARCHAR(254) NULL,
    password_hash VARCHAR(100) NOT NULL,
    preferred_language CHAR(2) NOT NULL DEFAULT 'rw',
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uq_account_username (username),
    UNIQUE KEY uq_account_email (email)
);

CREATE TABLE IF NOT EXISTS companies (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    name VARCHAR(180) NOT NULL,
    description VARCHAR(1000) NOT NULL,
    sector_id BIGINT NOT NULL,
    verification_status ENUM('UNVERIFIED','PENDING','VERIFIED','REJECTED')
        NOT NULL DEFAULT 'UNVERIFIED',
    verification_reason VARCHAR(1000) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_company_sector FOREIGN KEY (sector_id) REFERENCES sectors(id)
);

CREATE TABLE IF NOT EXISTS hr_accounts (
    account_id BIGINT PRIMARY KEY,
    company_id BIGINT NOT NULL,
    display_name VARCHAR(120) NOT NULL,
    CONSTRAINT fk_hr_account FOREIGN KEY (account_id) REFERENCES accounts(id),
    CONSTRAINT fk_hr_company FOREIGN KEY (company_id) REFERENCES companies(id)
);

CREATE TABLE IF NOT EXISTS system_admin (
    singleton_id TINYINT PRIMARY KEY DEFAULT 1,
    account_id BIGINT NOT NULL UNIQUE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_system_admin_singleton CHECK (singleton_id=1),
    CONSTRAINT fk_system_admin_account FOREIGN KEY (account_id) REFERENCES accounts(id)
);

CREATE TABLE IF NOT EXISTS password_reset_requests (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    account_id BIGINT NOT NULL,
    status ENUM('PENDING','APPROVED','COMPLETED','DENIED','EXPIRED')
        NOT NULL DEFAULT 'PENDING',
    reset_code_hash VARCHAR(100) NULL,
    reset_expires_at TIMESTAMP NULL,
    failed_attempts INT NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    reviewed_at TIMESTAMP NULL,
    reviewed_by BIGINT NULL,
    completed_at TIMESTAMP NULL,
    CONSTRAINT fk_password_reset_account FOREIGN KEY (account_id) REFERENCES accounts(id),
    CONSTRAINT fk_password_reset_reviewer FOREIGN KEY (reviewed_by) REFERENCES accounts(id),
    INDEX ix_password_reset_status (status, created_at),
    INDEX ix_password_reset_account (account_id, created_at)
);

CREATE TABLE IF NOT EXISTS company_appeals (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    company_id BIGINT NOT NULL,
    submitted_by BIGINT NOT NULL,
    reason VARCHAR(1000) NOT NULL,
    status ENUM('PENDING','APPROVED','REJECTED') NOT NULL DEFAULT 'PENDING',
    decision_reason VARCHAR(1000) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    decided_at TIMESTAMP NULL,
    CONSTRAINT fk_company_appeal_company FOREIGN KEY (company_id) REFERENCES companies(id),
    CONSTRAINT fk_company_appeal_submitter FOREIGN KEY (submitted_by) REFERENCES accounts(id),
    INDEX ix_company_appeals_status (status, created_at)
);

CREATE TABLE IF NOT EXISTS workers (
    account_id BIGINT PRIMARY KEY,
    nid_hmac CHAR(64) NOT NULL UNIQUE,
    phone CHAR(10) NOT NULL,
    gender_code ENUM('FEMALE','MALE','OTHER','PREFER_NOT_TO_SAY') NOT NULL,
    sector_id BIGINT NOT NULL,
    education_code VARCHAR(32) NULL,
    experience_months INT NULL,
    skills_json JSON NULL,
    CONSTRAINT fk_worker_account FOREIGN KEY (account_id) REFERENCES accounts(id),
    CONSTRAINT fk_worker_sector FOREIGN KEY (sector_id) REFERENCES sectors(id)
);

CREATE TABLE IF NOT EXISTS jobs (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    company_id BIGINT NOT NULL,
    created_by BIGINT NOT NULL,
    title VARCHAR(180) NOT NULL,
    category_code VARCHAR(40) NOT NULL,
    description_en TEXT NOT NULL,
    description_rw TEXT NULL,
    workers_required INT NOT NULL,
    sector_id BIGINT NOT NULL,
    education_code VARCHAR(32) NOT NULL DEFAULT 'NONE',
    experience_months INT NOT NULL DEFAULT 0,
    skills_json JSON NULL,
    disability_inclusion_code VARCHAR(40) NOT NULL,
    duration_value INT NOT NULL,
    duration_unit ENUM('WEEKS','MONTHS') NOT NULL,
    start_date DATE NOT NULL,
    expected_end_date DATE NOT NULL,
    application_deadline DATE NOT NULL,
    salary_description VARCHAR(500) NULL,
    status ENUM('DRAFT','PUBLISHED','CLOSED','CANCELLED','EXPIRED')
        NOT NULL DEFAULT 'DRAFT',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_job_company FOREIGN KEY (company_id) REFERENCES companies(id),
    CONSTRAINT fk_job_creator FOREIGN KEY (created_by) REFERENCES accounts(id),
    CONSTRAINT fk_job_sector FOREIGN KEY (sector_id) REFERENCES sectors(id),
    INDEX ix_jobs_status_deadline (status, application_deadline),
    INDEX ix_jobs_category (category_code)
);

CREATE TABLE IF NOT EXISTS applications (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    job_id BIGINT NOT NULL,
    worker_id BIGINT NOT NULL,
    status ENUM('SUBMITTED','UNDER_REVIEW','SHORTLISTED','ACCEPTED','REJECTED','WITHDRAWN')
        NOT NULL DEFAULT 'SUBMITTED',
    applied_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uq_application_job_worker (job_id, worker_id),
    CONSTRAINT fk_application_job FOREIGN KEY (job_id) REFERENCES jobs(id),
    CONSTRAINT fk_application_worker FOREIGN KEY (worker_id) REFERENCES workers(account_id)
);

CREATE TABLE IF NOT EXISTS employment_assignments (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    job_id BIGINT NOT NULL,
    worker_id BIGINT NOT NULL,
    start_date DATE NOT NULL,
    original_end_date DATE NOT NULL,
    current_end_date DATE NOT NULL,
    status ENUM('ACTIVE','COMPLETED','RELEASED_EARLY','TERMINATED')
        NOT NULL DEFAULT 'ACTIVE',
    released_at DATE NULL,
    release_reason VARCHAR(1000) NULL,
    UNIQUE KEY uq_assignment_job_worker (job_id, worker_id),
    CONSTRAINT fk_assignment_job FOREIGN KEY (job_id) REFERENCES jobs(id),
    CONSTRAINT fk_assignment_worker FOREIGN KEY (worker_id) REFERENCES workers(account_id)
);

CREATE TABLE IF NOT EXISTS attendance_records (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    assignment_id BIGINT NOT NULL,
    attendance_date DATE NOT NULL,
    status ENUM('PRESENT','ABSENT','LATE','EXCUSED') NOT NULL,
    recorded_by BIGINT NOT NULL,
    remarks VARCHAR(1000) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uq_attendance_assignment_date (assignment_id, attendance_date),
    CONSTRAINT fk_attendance_assignment FOREIGN KEY (assignment_id)
        REFERENCES employment_assignments(id),
    CONSTRAINT fk_attendance_recorder FOREIGN KEY (recorded_by) REFERENCES accounts(id)
);

CREATE TABLE IF NOT EXISTS performance_evaluations (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    assignment_id BIGINT NOT NULL UNIQUE,
    quality TINYINT NOT NULL,
    punctuality TINYINT NOT NULL,
    reliability TINYINT NOT NULL,
    teamwork TINYINT NOT NULL,
    conduct TINYINT NOT NULL,
    task_completion TINYINT NOT NULL,
    overall_rating DECIMAL(3,1) NOT NULL,
    feedback TEXT NULL,
    rated_by BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_performance_rating CHECK (
        quality BETWEEN 1 AND 10 AND punctuality BETWEEN 1 AND 10
        AND reliability BETWEEN 1 AND 10 AND teamwork BETWEEN 1 AND 10
        AND conduct BETWEEN 1 AND 10 AND task_completion BETWEEN 1 AND 10
        AND overall_rating BETWEEN 1 AND 10
    ),
    CONSTRAINT fk_performance_assignment FOREIGN KEY (assignment_id)
        REFERENCES employment_assignments(id),
    CONSTRAINT fk_performance_rater FOREIGN KEY (rated_by) REFERENCES accounts(id)
);

CREATE TABLE IF NOT EXISTS contract_extensions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    assignment_id BIGINT NOT NULL,
    previous_end_date DATE NOT NULL,
    new_end_date DATE NOT NULL,
    reason VARCHAR(1000) NOT NULL,
    approved_by BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_extension_assignment FOREIGN KEY (assignment_id)
        REFERENCES employment_assignments(id),
    CONSTRAINT fk_extension_approver FOREIGN KEY (approved_by) REFERENCES accounts(id)
);

CREATE TABLE IF NOT EXISTS notifications (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    account_id BIGINT NOT NULL,
    type_code VARCHAR(60) NOT NULL,
    parameters_json JSON NOT NULL,
    related_type VARCHAR(40) NULL,
    related_id BIGINT NULL,
    read_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_notification_account FOREIGN KEY (account_id) REFERENCES accounts(id),
    INDEX ix_notifications_unread (account_id, read_at, created_at)
);

CREATE TABLE IF NOT EXISTS audit_logs (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    account_id BIGINT NOT NULL,
    entity_type VARCHAR(60) NOT NULL,
    entity_id BIGINT NOT NULL,
    action_code VARCHAR(60) NOT NULL,
    reason VARCHAR(1000) NULL,
    changes_json JSON NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_audit_account FOREIGN KEY (account_id) REFERENCES accounts(id),
    INDEX ix_audit_entity (entity_type, entity_id, created_at)
);

CREATE TABLE IF NOT EXISTS job_reports (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    job_id BIGINT NOT NULL,
    worker_id BIGINT NOT NULL,
    reason_code VARCHAR(60) NOT NULL,
    details VARCHAR(1000) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uq_report_worker_job (job_id, worker_id),
    CONSTRAINT fk_report_job FOREIGN KEY (job_id) REFERENCES jobs(id),
    CONSTRAINT fk_report_worker FOREIGN KEY (worker_id) REFERENCES workers(account_id)
);

CREATE TABLE IF NOT EXISTS company_reports (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    company_id BIGINT NOT NULL,
    job_id BIGINT NOT NULL,
    worker_id BIGINT NOT NULL,
    reason_code VARCHAR(60) NOT NULL,
    details VARCHAR(1000) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uq_report_worker_company (company_id, worker_id),
    CONSTRAINT fk_company_report_company FOREIGN KEY (company_id) REFERENCES companies(id),
    CONSTRAINT fk_company_report_job FOREIGN KEY (job_id) REFERENCES jobs(id),
    CONSTRAINT fk_company_report_worker FOREIGN KEY (worker_id) REFERENCES workers(account_id),
    INDEX ix_company_reports_created (created_at)
);

CREATE TABLE IF NOT EXISTS worker_documents (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    worker_id BIGINT NOT NULL,
    document_type VARCHAR(32) NOT NULL,
    original_name VARCHAR(255) NOT NULL,
    storage_key CHAR(36) NOT NULL UNIQUE,
    content_length BIGINT NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    removed_at TIMESTAMP NULL,
    CONSTRAINT fk_worker_document_worker FOREIGN KEY (worker_id)
        REFERENCES workers(account_id),
    INDEX ix_worker_documents_active (worker_id, active, created_at)
);

ALTER TABLE accounts
    MODIFY COLUMN role ENUM('WORKER','HR','ADMIN') NOT NULL;

ALTER TABLE companies
    ADD COLUMN IF NOT EXISTS verification_reason VARCHAR(1000) NULL;

CREATE TABLE IF NOT EXISTS system_admin (
    singleton_id TINYINT PRIMARY KEY DEFAULT 1,
    account_id BIGINT NOT NULL UNIQUE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_system_admin_singleton CHECK (singleton_id=1),
    CONSTRAINT fk_system_admin_account FOREIGN KEY (account_id) REFERENCES accounts(id)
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

UPDATE companies SET verification_status='PENDING'
WHERE verification_status='UNVERIFIED';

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

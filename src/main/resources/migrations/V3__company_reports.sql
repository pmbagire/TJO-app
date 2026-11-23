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

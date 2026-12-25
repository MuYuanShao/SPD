CREATE TABLE staff_profile (
    staff_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    staff_no VARCHAR(50) NOT NULL UNIQUE,
    staff_name VARCHAR(50) NOT NULL,
    dept_id BIGINT UNSIGNED NOT NULL,
    job_title VARCHAR(100) NOT NULL COMMENT '业务岗位，不授予账号权限',
    user_id BIGINT UNSIGNED NULL UNIQUE,
    version INT UNSIGNED NOT NULL DEFAULT 1,
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    FOREIGN KEY (dept_id) REFERENCES sys_dept(dept_id),
    FOREIGN KEY (user_id) REFERENCES sys_user(user_id),
    KEY ix_staff_department(dept_id,staff_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

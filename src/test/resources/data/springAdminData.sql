-- Admin login for security ITs (issue #196). Same password as the `login` user.
INSERT INTO spring_user (id, label, first_name, last_name, email, enabled, password, date_created, last_updated)
VALUES (1610, 'admin', 'Admin', 'User', 'admin@example.test', TRUE,
        '{bcrypt}$2a$10$FMzmOkkfbApEWxS.4XzCKOR7EbbiwzkPEyGgYh6uQiPxurkpzRMa6',
        '2024-09-02 14:30:00', '2024-09-02 14:30:00');
INSERT INTO spring_role (id, label, description, spring_user_id, date_created, last_updated)
VALUES (1710, 'ROLE_ADMIN', 'admin', 1610, '2024-09-02 14:30:00', '2024-09-02 14:30:00');

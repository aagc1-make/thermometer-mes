-- =====================================================================
-- LB-06 多用户压测账号初始化（30 个）
--
-- 用途：课程要求“30 个账号并发登录，请求分散到 3 实例且登录态保持”。
-- 账号：lb01 ~ lb30，密码与 admin 相同（admin123），仅用于压测。
-- 幂等：已存在的账号不会重复插入。
-- 执行：
--   docker exec -i ktg-mysql-master mysql -uroot -p"$env:MYSQL_ROOT_PASSWORD" j2eedb < scripts/lb06-users.sql
-- 清理：
--   DELETE FROM sys_user WHERE user_name LIKE 'lb%' AND del_flag = '0';
-- =====================================================================
INSERT INTO sys_user (dept_id, user_name, nick_name, user_type, password, status, del_flag, create_by, create_time, remark)
WITH RECURSIVE seq AS (
    SELECT 1 AS n
    UNION ALL
    SELECT n + 1 FROM seq WHERE n < 30
)
SELECT 103,
       CONCAT('lb', LPAD(n, 2, '0')),
       CONCAT('压测用户', n),
       '00',
       '$2a$10$7JB720yubVSZvUI0rEqK/.VqGOZTH.ulu33dHOiBE8ByOhJIrdAu2',
       '0',
       '0',
       'admin',
       NOW(),
       'LB-06 多用户压测账号'
FROM seq
WHERE NOT EXISTS (
    SELECT 1 FROM sys_user u WHERE u.user_name = CONCAT('lb', LPAD(seq.n, 2, '0'))
);

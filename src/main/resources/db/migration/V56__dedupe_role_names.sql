-- Collapse duplicate role names inside a tenant (case and surrounding space).
-- Keeps the lowest id, moves users onto it, copies permissions, then deletes extras.

ALTER TABLE users ADD COLUMN IF NOT EXISTS user_role BIGINT;

CREATE TABLE IF NOT EXISTS role_permissions (
    role_id BIGINT NOT NULL,
    permission_id BIGINT NOT NULL,
    PRIMARY KEY (role_id, permission_id)
);

UPDATE users u
SET user_role = keeper.keep_id
FROM roles drop_role
JOIN (
    SELECT tenant_id,
           lower(btrim(role_name)) AS norm,
           min(id) AS keep_id
    FROM roles
    GROUP BY tenant_id, lower(btrim(role_name))
    HAVING count(*) > 1
) keeper
  ON keeper.tenant_id = drop_role.tenant_id
 AND keeper.norm = lower(btrim(drop_role.role_name))
WHERE u.user_role = drop_role.id
  AND drop_role.id <> keeper.keep_id;

INSERT INTO role_permissions (role_id, permission_id)
SELECT keeper.keep_id, rp.permission_id
FROM roles drop_role
JOIN (
    SELECT tenant_id,
           lower(btrim(role_name)) AS norm,
           min(id) AS keep_id
    FROM roles
    GROUP BY tenant_id, lower(btrim(role_name))
    HAVING count(*) > 1
) keeper
  ON keeper.tenant_id = drop_role.tenant_id
 AND keeper.norm = lower(btrim(drop_role.role_name))
JOIN role_permissions rp ON rp.role_id = drop_role.id
WHERE drop_role.id <> keeper.keep_id
  AND NOT EXISTS (
      SELECT 1
      FROM role_permissions existing
      WHERE existing.role_id = keeper.keep_id
        AND existing.permission_id = rp.permission_id
  );

DELETE FROM role_permissions rp
USING roles drop_role
JOIN (
    SELECT tenant_id,
           lower(btrim(role_name)) AS norm,
           min(id) AS keep_id
    FROM roles
    GROUP BY tenant_id, lower(btrim(role_name))
    HAVING count(*) > 1
) keeper
  ON keeper.tenant_id = drop_role.tenant_id
 AND keeper.norm = lower(btrim(drop_role.role_name))
WHERE rp.role_id = drop_role.id
  AND drop_role.id <> keeper.keep_id;

DELETE FROM roles drop_role
USING (
    SELECT tenant_id,
           lower(btrim(role_name)) AS norm,
           min(id) AS keep_id
    FROM roles
    GROUP BY tenant_id, lower(btrim(role_name))
    HAVING count(*) > 1
) keeper
WHERE drop_role.tenant_id = keeper.tenant_id
  AND lower(btrim(drop_role.role_name)) = keeper.norm
  AND drop_role.id <> keeper.keep_id;

UPDATE roles
SET role_name = btrim(role_name)
WHERE role_name <> btrim(role_name);

CREATE UNIQUE INDEX IF NOT EXISTS uk_roles_tenant_role_name_ci
    ON roles (tenant_id, lower(role_name));

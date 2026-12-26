-- dialect: postgresql [未实测]
-- change: alterColumn
-- frozen golden (WI17 T1); regenerate only with -Dnop.dbmigration.golden.update=true
alter table gm_t alter column name type VARCHAR(100)
alter table gm_t alter column name SET NOT NULL

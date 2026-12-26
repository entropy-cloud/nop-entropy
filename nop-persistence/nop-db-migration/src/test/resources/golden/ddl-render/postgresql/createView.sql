-- dialect: postgresql [未实测]
-- change: createView
-- frozen golden (WI17 T1); regenerate only with -Dnop.dbmigration.golden.update=true
create view gm_v as SELECT id FROM gm_t

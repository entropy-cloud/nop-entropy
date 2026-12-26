-- dialect: postgresql [未实测]
-- change: createIndex
-- frozen golden (WI17 T1); regenerate only with -Dnop.dbmigration.golden.update=true
create index idx_gm_name on gm_t (name) 

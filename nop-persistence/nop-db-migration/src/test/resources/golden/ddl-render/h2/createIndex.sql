-- dialect: h2 [measured]
-- change: createIndex
-- frozen golden (WI17 T1); regenerate only with -Dnop.dbmigration.golden.update=true
create index idx_gm_name on GM_T (NAME) 

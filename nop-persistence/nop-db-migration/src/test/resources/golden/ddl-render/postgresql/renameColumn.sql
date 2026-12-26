-- dialect: postgresql [未实测]
-- change: renameColumn
-- frozen golden (WI17 T1); regenerate only with -Dnop.dbmigration.golden.update=true
alter table gm_t rename column old_col to new_col 

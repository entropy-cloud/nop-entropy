-- dialect: h2 [measured]
-- change: renameColumn
-- frozen golden (WI17 T1); regenerate only with -Dnop.dbmigration.golden.update=true
alter table GM_T rename column OLD_COL to NEW_COL 

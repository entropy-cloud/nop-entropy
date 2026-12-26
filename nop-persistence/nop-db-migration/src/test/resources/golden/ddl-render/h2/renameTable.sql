-- dialect: h2 [measured]
-- change: renameTable
-- frozen golden (WI17 T1); regenerate only with -Dnop.dbmigration.golden.update=true
alter table GM_OLD rename to GM_NEW

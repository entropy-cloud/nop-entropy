-- dialect: h2 [measured]
-- change: dropColumn
-- frozen golden (WI17 T1); regenerate only with -Dnop.dbmigration.golden.update=true
alter table GM_T drop column EMAIL

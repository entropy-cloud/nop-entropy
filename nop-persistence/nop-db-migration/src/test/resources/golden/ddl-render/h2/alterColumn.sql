-- dialect: h2 [measured]
-- change: alterColumn
-- frozen golden (WI17 T1); regenerate only with -Dnop.dbmigration.golden.update=true
alter table GM_T alter column NAME SET DATA TYPE VARCHAR(100)
alter table GM_T alter column NAME SET NOT NULL

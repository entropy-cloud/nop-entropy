-- dialect: mysql5.7 [未实测]
-- change: alterColumn
-- frozen golden (WI17 T1); regenerate only with -Dnop.dbmigration.golden.update=true
alter table gm_t  modify column  NAME VARCHAR(100) NOT NULL

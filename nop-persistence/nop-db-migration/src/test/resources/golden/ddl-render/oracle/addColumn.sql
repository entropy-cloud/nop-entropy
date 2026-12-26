-- dialect: oracle [未实测]
-- change: addColumn
-- frozen golden (WI17 T1); regenerate only with -Dnop.dbmigration.golden.update=true
alter table gm_t add ( EMAIL VARCHAR2(50)  )

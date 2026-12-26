-- dialect: postgresql [未实测]
-- change: createTable
-- frozen golden (WI17 T1); regenerate only with -Dnop.dbmigration.golden.update=true
CREATE TABLE gm_t(
  id INT4 NOT NULL ,
  constraint PK_gm_t primary key (id)
)

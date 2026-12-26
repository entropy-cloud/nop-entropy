-- dialect: h2 [measured]
-- change: createTable
-- frozen golden (WI17 T1); regenerate only with -Dnop.dbmigration.golden.update=true
CREATE TABLE GM_T(
  ID INTEGER NOT NULL ,
  constraint PK_gm_t primary key (ID)
)

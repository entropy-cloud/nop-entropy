-- dialect: mysql5.7 [未实测]
-- change: createTable
-- frozen golden (WI17 T1); regenerate only with -Dnop.dbmigration.golden.update=true
CREATE TABLE gm_t(
  ID INTEGER NOT NULL ,
  constraint PK_gm_t primary key (ID)
)CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs

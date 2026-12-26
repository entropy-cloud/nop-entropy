-- dialect: h2 [measured]
-- change: createView
-- frozen golden (WI17 T1); regenerate only with -Dnop.dbmigration.golden.update=true
create view GM_V as SELECT id FROM gm_t

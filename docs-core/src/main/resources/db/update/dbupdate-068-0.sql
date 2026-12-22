create table T_ROUTE_STEP_READ (RSR_ID_C varchar(36) not null, RSR_IDROUTESTEP_C varchar(36) not null, RSR_IDUSER_C varchar(36) not null, RSR_READDATE_D timestamp, primary key (RSR_ID_C));
create index IDX_RSR_STEP on T_ROUTE_STEP_READ (RSR_IDROUTESTEP_C);
create index IDX_RSR_USER_READ on T_ROUTE_STEP_READ (RSR_IDUSER_C, RSR_READDATE_D);
update T_CONFIG set CFG_VALUE_C = '68' where CFG_ID_C = 'DB_VERSION';

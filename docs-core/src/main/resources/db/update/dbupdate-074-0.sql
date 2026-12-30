alter table T_USER_DELEGATION add column UDL_SCOPE_C varchar(20) default 'ALL' not null;
create table T_USER_DELEGATION_ROUTE_MODEL ( UDR_ID_C varchar(36) not null, UDR_IDDELEGATION_C varchar(36) not null, UDR_IDROUTEMODEL_C varchar(36) not null, primary key (UDR_ID_C) );
create unique index IDX_UDR_DELEGATION_MODEL on T_USER_DELEGATION_ROUTE_MODEL (UDR_IDDELEGATION_C, UDR_IDROUTEMODEL_C);
create index IDX_UDR_MODEL on T_USER_DELEGATION_ROUTE_MODEL (UDR_IDROUTEMODEL_C);
update T_CONFIG set CFG_VALUE_C = '74' where CFG_ID_C = 'DB_VERSION';

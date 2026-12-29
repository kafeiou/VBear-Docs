create table T_USER_DELEGATION ( UDL_ID_C varchar(36) not null, UDL_IDPRINCIPAL_C varchar(36) not null, UDL_IDDELEGATE_C varchar(36) not null, UDL_ENABLED_B boolean default true not null, UDL_STARTDATE_D timestamp, UDL_ENDDATE_D timestamp, UDL_NOTE_C varchar(200), UDL_CREATEDBY_C varchar(36) not null, UDL_CREATEDATE_D timestamp not null, UDL_UPDATEDATE_D timestamp not null, primary key (UDL_ID_C) );
create unique index IDX_UDL_PRINCIPAL_DELEGATE on T_USER_DELEGATION (UDL_IDPRINCIPAL_C, UDL_IDDELEGATE_C);
create index IDX_UDL_DELEGATE on T_USER_DELEGATION (UDL_IDDELEGATE_C);
alter table T_AUTHENTICATION_TOKEN add column AUT_DELEGATEID_C varchar(36);
alter table T_ROUTE_STEP add column RTP_IDDELEGATEDFOR_C varchar(36);
update T_CONFIG set CFG_VALUE_C = '71' where CFG_ID_C = 'DB_VERSION';

alter table T_SHARE add column SHA_ALLOWUPLOAD_B boolean default false not null;
alter table T_SHARE add column SHA_UPLOADONLY_B boolean default false not null;
alter table T_SHARE add column SHA_REQUIREUPLOADERNAME_B boolean default false not null;
alter table T_SHARE add column SHA_EXPIREDATE_D timestamp;
alter table T_SHARE add column SHA_MAXUPLOADCOUNT_N int;
alter table T_SHARE add column SHA_IDUSER_C varchar(36);
update T_CONFIG set CFG_VALUE_C = '70' where CFG_ID_C = 'DB_VERSION';
